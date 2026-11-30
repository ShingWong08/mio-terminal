// Mio Terminal: JNI bridge that starts a process on a new pseudo-terminal.
//
// Java side: dev.shingwong08.mioterminal.pty.Pty
//   createSession(cmd, argv, cwd, envp, rows, cols) -> int[] { masterFd, pid, startupFd }
//   setWindowSize(fd, rows, cols, widthPx, heightPx)
//   waitFor(pid) -> exit code, or -signal if the process was killed by a signal
//   signalGroup(pid, signal)
//
// The child of fork() is a copy of a multi-threaded ART process with only one thread left.
// Between fork() and execve() it therefore makes raw system calls only: libc's close() runs
// fdsan checks (closing an fd that Java owns aborts or dumps a backtrace, which can hang in
// such a child), and ART's libsigchain wraps the signal functions.
//
// startupFd reports progress: the child writes one byte per completed step (see STAGE_*), and
// the pipe closes when execve() succeeds. On failure it writes STAGE_EXEC_FAILED and errno.

#include <jni.h>

#include <errno.h>
#include <fcntl.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <sys/utsname.h>
#include <sys/wait.h>
#include <termios.h>
#include <unistd.h>

// The Java class is found by these names: they must match the package and class.
#define JNI_FN(name) Java_dev_shingwong08_mioterminal_pty_Pty_##name

enum {
    STAGE_FORKED = 1,
    STAGE_SIGNALS_RESET = 2,
    STAGE_NEW_SESSION = 3,
    STAGE_TERMINAL_OPENED = 4,
    STAGE_CONTROLLING_TERMINAL = 5,
    STAGE_STDIO_CONNECTED = 6,
    STAGE_FDS_CLOSED = 7,
    STAGE_CWD_SET = 8,
    STAGE_EXEC = 9,
    STAGE_EXEC_FAILED = 255,
};

// The child keeps the startup pipe on this descriptor, above stdin/stdout/stderr.
#define STARTUP_FD 3
#define LAST_STDIO_FD 2

// close_range() exists from Linux 5.9 on.
#define CLOSE_RANGE_KERNEL_MAJOR 5
#define CLOSE_RANGE_KERNEL_MINOR 9

// Without /proc/self/fd, descriptors are closed one by one up to the limit (at most this many).
#define FALLBACK_FD_LIMIT 4096
#define MAX_FD_LIMIT 65536

#define DIRENT_BUFFER_SIZE 2048
#define MESSAGE_BUFFER_SIZE 256
#define ERRNO_LINE_SIZE 96
#define ERRNO_DIGITS_SIZE 12

// Room kept at the end of the errno line for the number and CR LF.
#define ERRNO_NUMBER_ROOM 16
#define SLAVE_NAME_SIZE 64
#define MAX_SIGNAL 64
#define MAX_ERRNO_BYTE 255
#define DECIMAL 10

// The shell's code for "the command could not be executed".
#define EXIT_EXEC_FAILED 127

// waitFor() result when waitpid() itself fails.
#define WAIT_FAILED (-255)

// createSession() returns { masterFd, pid, startupFd }.
#define SESSION_RESULT_COUNT 3

/**
 * Throws java.io.IOException with "<what>: <strerror(error)>".
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - what (const char *): What failed, e.g. "fork".
 *         - error (int): The errno value.
 */
static void throwIoException(JNIEnv *env, const char *what, int error) {
    char message[MESSAGE_BUFFER_SIZE];
    snprintf(message, sizeof message, "%s: %s", what, strerror(error));
    jclass exceptionClass = (*env)->FindClass(env, "java/io/IOException");
    if (exceptionClass != NULL) (*env)->ThrowNew(env, exceptionClass, message);
}

/**
 * Frees a NULL-terminated array of strings made by [copyStrings].
 *
 * Parameters:
 *     Mandatory:
 *         - strings (char **): The array, or NULL.
 */
static void freeStrings(char **strings) {
    if (strings == NULL) return;
    for (char **eachString = strings; *eachString != NULL; eachString++) free(*eachString);
    free(strings);
}

/**
 * Copies a Java String[] into a NULL-terminated array of malloc'ed C strings.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - array (jobjectArray): The Java array (null gives an empty array; null elements
 *           become "").
 * Returns:
 *     char **: The copy (free it with [freeStrings]), or NULL when out of memory.
 */
static char **copyStrings(JNIEnv *env, jobjectArray array) {
    jsize count = array == NULL ? 0 : (*env)->GetArrayLength(env, array);
    char **copies = calloc((size_t) count + 1, sizeof(char *));
    if (copies == NULL) return NULL;
    for (jsize index = 0; index < count; index++) {
        jstring element = (jstring) (*env)->GetObjectArrayElement(env, array, index);
        const char *utf = element == NULL ? "" : (*env)->GetStringUTFChars(env, element, NULL);
        if (utf == NULL) {
            freeStrings(copies);
            return NULL;
        }
        copies[index] = strdup(utf);
        if (element != NULL) {
            (*env)->ReleaseStringUTFChars(env, element, utf);
            (*env)->DeleteLocalRef(env, element);
        }
        if (copies[index] == NULL) {
            freeStrings(copies);
            return NULL;
        }
    }
    return copies;
}

/**
 * Copies a Java String into a malloc'ed C string.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - string (jstring): The Java string.
 * Returns:
 *     char *: The copy (free it), or NULL when out of memory.
 */
static char *copyString(JNIEnv *env, jstring string) {
    const char *utf = (*env)->GetStringUTFChars(env, string, NULL);
    if (utf == NULL) return NULL;
    char *copy = strdup(utf);
    (*env)->ReleaseStringUTFChars(env, string, utf);
    return copy;
}

// ---------------------------------------------------------------------------------------------
// Child-side helpers: raw system calls only.

/**
 * write(2) without libc.
 *
 * Parameters:
 *     Mandatory:
 *         - fd (int): Where to write.
 *         - buffer (const void *): The bytes.
 *         - length (size_t): How many.
 */
static void childWrite(int fd, const void *buffer, size_t length) {
    syscall(__NR_write, fd, buffer, length);
}

/**
 * Reports a completed start-up step on the startup pipe.
 *
 * Parameters:
 *     Mandatory:
 *         - stage (unsigned char): One of STAGE_*.
 */
static void childStage(unsigned char stage) {
    childWrite(STARTUP_FD, &stage, 1);
}

/**
 * close(2) without libc (and so without fdsan).
 *
 * Parameters:
 *     Mandatory:
 *         - fd (int): The descriptor.
 */
static void childClose(int fd) {
    syscall(__NR_close, fd);
}

// The kernel's struct linux_dirent64, as getdents64 fills it in.
struct kernel_dirent64 {
    uint64_t d_ino;
    int64_t d_off;
    unsigned short d_reclen;
    unsigned char d_type;
    char d_name[];
};

/**
 * Compares the running kernel's version with major.minor.
 *
 * Parameters:
 *     Mandatory:
 *         - major (int): e.g. 5.
 *         - minor (int): e.g. 9.
 * Returns:
 *     int: 1 when the kernel is that version or newer, 0 otherwise (or when unknown).
 */
static int isKernelAtLeast(int major, int minor) {
    struct utsname name;
    if (syscall(__NR_uname, &name) != 0) return 0;
    int kernelMajor = 0;
    int kernelMinor = 0;
    const char *position = name.release;
    while (*position >= '0' && *position <= '9') kernelMajor = kernelMajor * DECIMAL + (*position++ - '0');
    if (*position == '.') position++;
    while (*position >= '0' && *position <= '9') kernelMinor = kernelMinor * DECIMAL + (*position++ - '0');
    return kernelMajor > major || (kernelMajor == major && kernelMinor >= minor);
}

/**
 * Closes every descriptor from lowFd up. close_range needs Linux 5.9; older kernels (e.g. 4.14
 * on many custom ROMs) list /proc/self/fd instead of trying tens of thousands of numbers.
 *
 * Parameters:
 *     Mandatory:
 *         - lowFd (int): The first descriptor to close.
 */
static void childCloseFdsFrom(int lowFd) {
#ifdef __NR_close_range
    if (isKernelAtLeast(CLOSE_RANGE_KERNEL_MAJOR, CLOSE_RANGE_KERNEL_MINOR) &&
        syscall(__NR_close_range, lowFd, ~0U, 0) == 0) {
        return;
    }
#endif
    int dir = (int) syscall(__NR_openat, AT_FDCWD, "/proc/self/fd", O_RDONLY | O_DIRECTORY | O_CLOEXEC);
    if (dir >= 0) {
        char buffer[DIRENT_BUFFER_SIZE];
        long count;
        while ((count = syscall(__NR_getdents64, dir, buffer, sizeof buffer)) > 0) {
            for (long offset = 0; offset < count;) {
                struct kernel_dirent64 *entry = (struct kernel_dirent64 *) (buffer + offset);
                offset += entry->d_reclen;
                int fd = 0;
                int digits = 0;
                for (const char *eachChar = entry->d_name; *eachChar >= '0' && *eachChar <= '9'; eachChar++, digits++) {
                    fd = fd * DECIMAL + (*eachChar - '0');
                }
                if (digits > 0 && entry->d_name[digits] == '\0' && fd >= lowFd && fd != dir) childClose(fd);
            }
        }
        childClose(dir);
        return;
    }
    struct rlimit limit;
    long maxFd = FALLBACK_FD_LIMIT;
    if (syscall(__NR_prlimit64, 0, RLIMIT_NOFILE, NULL, &limit) == 0 && limit.rlim_cur != RLIM_INFINITY) {
        maxFd = (long) limit.rlim_cur;
    }
    if (maxFd > MAX_FD_LIMIT) maxFd = MAX_FD_LIMIT;
    for (long eachFd = lowFd; eachFd < maxFd; eachFd++) childClose((int) eachFd);
}

// The kernel's struct sigaction (arm64), used directly so ART's libsigchain is not involved.
struct kernel_sigaction {
    void *handler;
    unsigned long flags;
    void *restorer;
    uint64_t mask;
};

/** Unblocks every signal and puts every handler back to the default (SIG_DFL). */
static void childResetSignals(void) {
    uint64_t noSignals = 0;
    syscall(__NR_rt_sigprocmask, SIG_SETMASK, &noSignals, NULL, sizeof noSignals);
    struct kernel_sigaction defaultAction = {.handler = NULL};  // NULL is SIG_DFL
    for (int eachSignal = 1; eachSignal <= MAX_SIGNAL; eachSignal++) {
        if (eachSignal == SIGKILL || eachSignal == SIGSTOP) continue;
        syscall(__NR_rt_sigaction, eachSignal, &defaultAction, NULL, sizeof defaultAction.mask);
    }
}

/**
 * Writes "<prefix><error>\r\n" without libc (no printf in the child).
 *
 * Parameters:
 *     Mandatory:
 *         - fd (int): Where to write (the terminal).
 *         - prefix (const char *): The text before the number.
 *         - error (int): The errno value.
 */
static void childWriteErrno(int fd, const char *prefix, int error) {
    char line[ERRNO_LINE_SIZE];
    size_t length = 0;
    while (prefix[length] != '\0' && length < sizeof line - ERRNO_NUMBER_ROOM) {
        line[length] = prefix[length];
        length++;
    }
    char digits[ERRNO_DIGITS_SIZE];
    int digitCount = 0;
    unsigned value = (unsigned) error;
    do {
        digits[digitCount++] = (char) ('0' + value % DECIMAL);
        value /= DECIMAL;
    } while (value != 0 && digitCount < (int) sizeof digits);
    while (digitCount > 0) line[length++] = digits[--digitCount];
    line[length++] = '\r';
    line[length++] = '\n';
    childWrite(fd, line, length);
}

/**
 * Reports a failure on the startup pipe and on the terminal, then ends the child.
 *
 * Parameters:
 *     Mandatory:
 *         - what (const char *): The message, e.g. "execve failed, errno ".
 */
static void childFail(const char *what) {
    int error = errno;
    unsigned char report[2] = {STAGE_EXEC_FAILED, (unsigned char) (error > MAX_ERRNO_BYTE ? MAX_ERRNO_BYTE : error)};
    childWrite(STARTUP_FD, report, sizeof report);
    childWriteErrno(STDOUT_FILENO, what, error);
    syscall(__NR_exit_group, EXIT_EXEC_FAILED);
}

/**
 * The child after fork(): a new session on the terminal, clean signals and descriptors, then
 * execve(). Never returns.
 *
 * Parameters:
 *     Mandatory:
 *         - startupWrite (int): Write end of the startup pipe.
 *         - slaveName (const char *): Path of the terminal's slave side, e.g. /dev/pts/3.
 *         - cwd (const char *): The working directory ("/" when it cannot be entered).
 *         - command (const char *): The file to execute.
 *         - argv (char **): The arguments.
 *         - envp (char **): The environment.
 */
static void runChild(int startupWrite, const char *slaveName, const char *cwd, const char *command,
                     char **argv, char **envp) {
    // Put the startup pipe on STARTUP_FD (close-on-exec, so execve() closes it).
    if (startupWrite != STARTUP_FD) {
        syscall(__NR_dup3, startupWrite, STARTUP_FD, O_CLOEXEC);
        childClose(startupWrite);
    }
    childStage(STAGE_FORKED);

    childResetSignals();
    childStage(STAGE_SIGNALS_RESET);

    syscall(__NR_setsid);
    childStage(STAGE_NEW_SESSION);

    int slave = (int) syscall(__NR_openat, AT_FDCWD, slaveName, O_RDWR);
    if (slave < 0) childFail("cannot open the terminal, errno ");
    if (slave == STARTUP_FD) {
        // Should not happen (fd 3 is taken), but never lose the terminal or the pipe.
        int moved = (int) syscall(__NR_fcntl, slave, F_DUPFD_CLOEXEC, STARTUP_FD + 1);
        slave = moved;
    }
    childStage(STAGE_TERMINAL_OPENED);

    syscall(__NR_ioctl, slave, TIOCSCTTY, 0);
    childStage(STAGE_CONTROLLING_TERMINAL);

    for (int eachFd = 0; eachFd <= LAST_STDIO_FD; eachFd++) {
        if (slave != eachFd) syscall(__NR_dup3, slave, eachFd, 0);
    }
    if (slave > LAST_STDIO_FD) childClose(slave);
    childStage(STAGE_STDIO_CONNECTED);

    childCloseFdsFrom(STARTUP_FD + 1);
    childStage(STAGE_FDS_CLOSED);

    if (syscall(__NR_chdir, cwd) != 0) syscall(__NR_chdir, "/");
    childStage(STAGE_CWD_SET);

    childStage(STAGE_EXEC);
    syscall(__NR_execve, command, argv, envp);
    childFail("execve failed, errno ");
}

// ---------------------------------------------------------------------------------------------

/**
 * Pty.createSession: opens a pseudo-terminal and starts a program on it.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - clazz (jclass): The Pty class.
 *         - javaCommand (jstring): The file to execute.
 *         - javaArgs (jobjectArray): The arguments, including argv[0].
 *         - javaCwd (jstring): The working directory.
 *         - javaEnv (jobjectArray): The environment, as "NAME=value" strings.
 *         - rows (jint): Terminal height in rows.
 *         - cols (jint): Terminal width in columns.
 * Returns:
 *     jintArray: { masterFd, pid, startupFd }, owned by the caller; NULL with an IOException
 *     thrown when something failed.
 */
JNIEXPORT jintArray JNICALL
JNI_FN(createSession)(JNIEnv *env, jclass clazz, jstring javaCommand, jobjectArray javaArgs, jstring javaCwd,
                      jobjectArray javaEnv, jint rows, jint cols) {
    jintArray result = NULL;
    int master = -1;
    int startup[2] = {-1, -1};
    char *command = copyString(env, javaCommand);
    char *cwd = copyString(env, javaCwd);
    char **argv = copyStrings(env, javaArgs);
    char **envp = copyStrings(env, javaEnv);
    if (command == NULL || cwd == NULL || argv == NULL || envp == NULL) {
        throwIoException(env, "out of memory", ENOMEM);
        goto cleanup;
    }

    master = posix_openpt(O_RDWR | O_NOCTTY | O_CLOEXEC);
    if (master < 0) {
        throwIoException(env, "posix_openpt", errno);
        goto cleanup;
    }
    if (grantpt(master) != 0 || unlockpt(master) != 0) {
        throwIoException(env, "grantpt/unlockpt", errno);
        goto cleanup;
    }
    char slaveName[SLAVE_NAME_SIZE];
    int error = ptsname_r(master, slaveName, sizeof slaveName);
    if (error != 0) {
        throwIoException(env, "ptsname_r", error);
        goto cleanup;
    }

    struct termios settings;
    if (tcgetattr(master, &settings) == 0) {
        settings.c_iflag |= IUTF8;            // erase whole UTF-8 characters in canonical mode
        settings.c_iflag &= ~(IXON | IXOFF);  // Ctrl+S must not freeze the screen
        tcsetattr(master, TCSANOW, &settings);
    }
    struct winsize size = {.ws_row = (unsigned short) rows, .ws_col = (unsigned short) cols};
    ioctl(master, TIOCSWINSZ, &size);

    if (pipe2(startup, O_CLOEXEC) != 0) {
        throwIoException(env, "pipe2", errno);
        goto cleanup;
    }

    pid_t pid = fork();
    if (pid < 0) {
        throwIoException(env, "fork", errno);
        goto cleanup;
    }
    if (pid == 0) {
        runChild(startup[1], slaveName, cwd, command, argv, envp);
        syscall(__NR_exit_group, EXIT_EXEC_FAILED);  // not reached
    }

    close(startup[1]);
    startup[1] = -1;
    result = (*env)->NewIntArray(env, SESSION_RESULT_COUNT);
    if (result != NULL) {
        jint values[SESSION_RESULT_COUNT] = {master, pid, startup[0]};
        (*env)->SetIntArrayRegion(env, result, 0, SESSION_RESULT_COUNT, values);
        master = -1;      // now owned by the caller
        startup[0] = -1;  // likewise
    }

cleanup:
    if (master >= 0) close(master);
    if (startup[0] >= 0) close(startup[0]);
    if (startup[1] >= 0) close(startup[1]);
    free(command);
    free(cwd);
    freeStrings(argv);
    freeStrings(envp);
    return result;
}

/**
 * Pty.setWindowSize: tells the terminal its new size; the kernel then sends SIGWINCH to the
 * terminal's foreground process group.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - clazz (jclass): The Pty class.
 *         - fd (jint): The master side.
 *         - rows (jint): Height in rows.
 *         - cols (jint): Width in columns.
 *         - widthPx (jint): Width in pixels.
 *         - heightPx (jint): Height in pixels.
 */
JNIEXPORT void JNICALL
JNI_FN(setWindowSize)(JNIEnv *env, jclass clazz, jint fd, jint rows, jint cols, jint widthPx, jint heightPx) {
    struct winsize size = {
            .ws_row = (unsigned short) rows,
            .ws_col = (unsigned short) cols,
            .ws_xpixel = (unsigned short) widthPx,
            .ws_ypixel = (unsigned short) heightPx,
    };
    ioctl(fd, TIOCSWINSZ, &size);
}

/**
 * Pty.waitFor: blocks until a process exits.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - clazz (jclass): The Pty class.
 *         - pid (jint): The process.
 * Returns:
 *     jint: Its exit code, minus the signal that killed it, or -255 when waiting failed.
 */
JNIEXPORT jint JNICALL
JNI_FN(waitFor)(JNIEnv *env, jclass clazz, jint pid) {
    int status = 0;
    while (waitpid(pid, &status, 0) < 0) {
        if (errno != EINTR) return WAIT_FAILED;
    }
    if (WIFEXITED(status)) return WEXITSTATUS(status);
    if (WIFSIGNALED(status)) return -WTERMSIG(status);
    return 0;
}

/**
 * Pty.signalGroup: signals the process group a process leads; the child called setsid(), so
 * its group id equals its pid. Falls back to the process alone.
 *
 * Parameters:
 *     Mandatory:
 *         - env (JNIEnv *): The JNI environment.
 *         - clazz (jclass): The Pty class.
 *         - pid (jint): The group leader.
 *         - signalNumber (jint): The signal.
 */
JNIEXPORT void JNICALL
JNI_FN(signalGroup)(JNIEnv *env, jclass clazz, jint pid, jint signalNumber) {
    if (kill(-pid, signalNumber) != 0) kill(pid, signalNumber);
}
