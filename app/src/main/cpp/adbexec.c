// Mio Terminal: adb launcher (installed as nativeLibraryDir/libadbexec.so).
//
// Every adb invocation from the app and from its terminals goes through this program.
//
// $MIO_ADB       path of the adb to run (set by the app)
// $MIO_ADB_MODE  "linker" (default) or "direct"
//
// linker: the adb lives in the app's writable files directory. A targetSdk >= 29 app may not
//         execve() such a file, but the system linker may load it:
//             execve("/system/bin/linker64", {"linker64", adb, args...})
//         An adb loaded this way cannot start its own server: it re-executes /proc/self/exe,
//         which is now the linker. So this launcher starts the server first, detached:
//             adb server nodaemon
// direct: the adb is a file the app may execute (the copy bundled in the APK).
//
// The server address comes from $ADB_SERVER_SOCKET (localfilesystem:PATH or tcp:[HOST:]PORT),
// which the server reads from the same environment.

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/file.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <sys/wait.h>
#include <unistd.h>

extern char **environ;

#define LINKER "/system/bin/linker64"

// How long to wait for a freshly started server to accept connections, and how often to try.
#define SERVER_START_TIMEOUT_MS 5000
#define POLL_INTERVAL_MS 50
#define MICROSECONDS_PER_MILLISECOND 1000

#define LOCAL_SOCKET_PREFIX "localfilesystem:"
#define TCP_PREFIX "tcp:"
#define DEFAULT_SERVER_PORT 5037
#define MAX_PORT 65535

#define PATH_BUFFER_SIZE 512

// rw for the owner only: the lock and the log are private to the app.
#define PRIVATE_FILE_MODE 0600

// The shell's code for "the command could not be executed".
#define EXIT_EXEC_FAILED 127

/**
 * Tells whether adb is loaded through the system linker.
 *
 * Returns:
 *     int: 1 for linker mode (the default), 0 when $MIO_ADB_MODE is "direct".
 */
static int isLinkerMode(void) {
    const char *mode = getenv("MIO_ADB_MODE");
    return mode == NULL || strcmp(mode, "direct") != 0;
}

/**
 * The file to execve() for an adb.
 *
 * Parameters:
 *     Mandatory:
 *         - adb (const char *): Path of the adb.
 * Returns:
 *     const char *: The linker in linker mode, the adb itself in direct mode.
 */
static const char *executablePath(const char *adb) {
    return isLinkerMode() ? LINKER : adb;
}

/**
 * Builds argv for running adb with some arguments.
 *
 * Parameters:
 *     Mandatory:
 *         - adb (const char *): Path of the adb.
 *         - args (char *const *): The adb arguments.
 *         - argCount (int): How many arguments.
 * Returns:
 *     char **: A NULL-terminated argv ("linker64" first in linker mode), or NULL when out of
 *     memory. The strings are not copied.
 */
static char **buildAdbArgv(const char *adb, char *const *args, int argCount) {
    char **argv = calloc((size_t) argCount + 3, sizeof(char *));
    if (argv == NULL) return NULL;
    int position = 0;
    if (isLinkerMode()) argv[position++] = (char *) LINKER;
    argv[position++] = (char *) adb;
    for (int eachArg = 0; eachArg < argCount; eachArg++) argv[position++] = args[eachArg];
    argv[position] = NULL;
    return argv;
}

/**
 * Connects to the adb server named by $ADB_SERVER_SOCKET (a Unix socket or a TCP port), or by
 * $ANDROID_ADB_SERVER_PORT, or on the default port 5037.
 *
 * Returns:
 *     int: A connected socket, or -1 when nothing is listening.
 */
static int connectServer(void) {
    const char *spec = getenv("ADB_SERVER_SOCKET");
    size_t localPrefixLength = sizeof LOCAL_SOCKET_PREFIX - 1;
    if (spec != NULL && strncmp(spec, LOCAL_SOCKET_PREFIX, localPrefixLength) == 0) {
        struct sockaddr_un address;
        memset(&address, 0, sizeof address);
        address.sun_family = AF_UNIX;
        const char *path = spec + localPrefixLength;
        if (strlen(path) >= sizeof address.sun_path) return -1;
        strcpy(address.sun_path, path);
        int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
        if (fd < 0) return -1;
        if (connect(fd, (struct sockaddr *) &address, sizeof address) != 0) {
            close(fd);
            return -1;
        }
        return fd;
    }

    long port = DEFAULT_SERVER_PORT;
    if (spec != NULL && strncmp(spec, TCP_PREFIX, sizeof TCP_PREFIX - 1) == 0) {
        port = strtol(strrchr(spec, ':') + 1, NULL, 10);
    } else if (getenv("ANDROID_ADB_SERVER_PORT") != NULL) {
        port = strtol(getenv("ANDROID_ADB_SERVER_PORT"), NULL, 10);
    }
    if (port <= 0 || port > MAX_PORT) return -1;
    struct sockaddr_in address;
    memset(&address, 0, sizeof address);
    address.sin_family = AF_INET;
    address.sin_port = htons((uint16_t) port);
    address.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    int fd = socket(AF_INET, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) return -1;
    if (connect(fd, (struct sockaddr *) &address, sizeof address) != 0) {
        close(fd);
        return -1;
    }
    return fd;
}

/**
 * Returns:
 *     int: 1 when the adb server accepts connections, 0 otherwise.
 */
static int isServerRunning(void) {
    int fd = connectServer();
    if (fd < 0) return 0;
    close(fd);
    return 1;
}

/**
 * Serializes server start-up between launchers. Two servers racing for a localfilesystem
 * socket would unlink each other's socket file (libcutils unlinks the path before bind()).
 *
 * Returns:
 *     int: The locked file (close it to unlock), or -1 when there is no $TMPDIR or the lock
 *     file cannot be opened.
 */
static int takeLock(void) {
    const char *tmp = getenv("TMPDIR");
    if (tmp == NULL || tmp[0] == '\0') return -1;
    char path[PATH_BUFFER_SIZE];
    snprintf(path, sizeof path, "%s/adbexec.lock", tmp);
    int fd = open(path, O_RDWR | O_CREAT | O_CLOEXEC, PRIVATE_FILE_MODE);
    if (fd >= 0) flock(fd, LOCK_EX);
    return fd;
}

/**
 * Starts `adb server nodaemon` in its own session, logging to $TMPDIR/adb.<uid>.log, and waits
 * until it accepts connections.
 *
 * Parameters:
 *     Mandatory:
 *         - adb (const char *): Path of the adb.
 * Returns:
 *     int: 0 when the server is up, -1 when it could not start, exited, or took too long.
 */
static int startServer(const char *adb) {
    char *args[] = {"server", "nodaemon"};
    char **argv = buildAdbArgv(adb, args, 2);
    if (argv == NULL) return -1;

    char logPath[PATH_BUFFER_SIZE] = "";
    const char *tmp = getenv("TMPDIR");
    if (tmp != NULL && tmp[0] != '\0') {
        snprintf(logPath, sizeof logPath, "%s/adb.%u.log", tmp, (unsigned) getuid());
    }

    pid_t pid = fork();
    if (pid < 0) return -1;
    if (pid == 0) {
        // Own session: closing the terminal that started it must not hang it up.
        setsid();
        int devNull = open("/dev/null", O_RDWR);
        int log = logPath[0] != '\0' ? open(logPath, O_WRONLY | O_CREAT | O_APPEND, PRIVATE_FILE_MODE) : -1;
        if (log < 0) log = devNull;
        dup2(devNull, STDIN_FILENO);
        dup2(log, STDOUT_FILENO);
        dup2(log, STDERR_FILENO);
        if (log > STDERR_FILENO) close(log);
        if (devNull > STDERR_FILENO) close(devNull);
        execve(executablePath(adb), argv, environ);
        _exit(EXIT_EXEC_FAILED);
    }

    for (int waited = 0; waited < SERVER_START_TIMEOUT_MS; waited += POLL_INTERVAL_MS) {
        if (isServerRunning()) return 0;
        int status;
        if (waitpid(pid, &status, WNOHANG) == pid) return -1;  // the server exited
        usleep(POLL_INTERVAL_MS * MICROSECONDS_PER_MILLISECOND);
    }
    return -1;
}

/**
 * Parameters:
 *     Mandatory:
 *         - arg (const char *): An adb option.
 * Returns:
 *     int: 1 when the option takes the next argument as its value (-s SERIAL, -t ID, ...).
 */
static int isOptionWithValue(const char *arg) {
    return strcmp(arg, "-s") == 0 || strcmp(arg, "-t") == 0 || strcmp(arg, "--one-device") == 0;
}

/**
 * Tells whether an adb command line talks to our server (and so needs it running first).
 *
 * Parameters:
 *     Mandatory:
 *         - argc (int): Number of arguments, including argv[0].
 *         - argv (char **): The arguments.
 * Returns:
 *     int: 1 when the server is needed; 0 for local commands (version, help, keygen, ...),
 *     for an explicit server address (-P, -H, -L) and for no command at all.
 */
static int needsServer(int argc, char **argv) {
    static const char *const localCommands[] = {
            "version", "help", "keygen", "kill-server", "server", "nodaemon", "fork-server", NULL,
    };
    for (int index = 1; index < argc; index++) {
        const char *arg = argv[index];
        if (arg[0] != '-') {
            for (const char *const *eachCommand = localCommands; *eachCommand != NULL; eachCommand++) {
                if (strcmp(arg, *eachCommand) == 0) return 0;
            }
            return 1;
        }
        // An explicit server address means the user manages that server.
        if (strncmp(arg, "-P", 2) == 0 || strncmp(arg, "-H", 2) == 0 || strncmp(arg, "-L", 2) == 0) return 0;
        if (strcmp(arg, "--version") == 0 || strcmp(arg, "--help") == 0 || strcmp(arg, "-h") == 0) return 0;
        if (isOptionWithValue(arg)) index++;
    }
    return 0;  // no command: adb prints its help
}

/**
 * Starts the server if the command needs it, then replaces itself with adb.
 *
 * Parameters:
 *     Mandatory:
 *         - argc (int): Number of arguments.
 *         - argv (char **): `adb` and its arguments, as typed.
 * Returns:
 *     int: Only returns on failure: 1 without $MIO_ADB, 127 when adb cannot be executed.
 */
int main(int argc, char **argv) {
    const char *adb = getenv("MIO_ADB");
    if (adb == NULL || adb[0] == '\0') {
        fprintf(stderr, "adb: MIO_ADB is not set; run adb from a Mio Terminal session\n");
        return 1;
    }

    if (needsServer(argc, argv) && !isServerRunning()) {
        int lock = takeLock();
        if (!isServerRunning() && startServer(adb) != 0) {
            fprintf(stderr, "adb: could not start the adb server (log: %s/adb.%u.log)\n",
                    getenv("TMPDIR") != NULL ? getenv("TMPDIR") : "$TMPDIR", (unsigned) getuid());
        }
        if (lock >= 0) close(lock);
    }

    char **adbArgv = buildAdbArgv(adb, argv + 1, argc - 1);
    if (adbArgv == NULL) return 1;
    execve(executablePath(adb), adbArgv, environ);
    fprintf(stderr, "adb: cannot execute %s: %s\n", executablePath(adb), strerror(errno));
    return EXIT_EXEC_FAILED;
}
