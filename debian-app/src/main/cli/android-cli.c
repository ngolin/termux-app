#include <errno.h>
#include <err.h>
#include <signal.h>
#include <stdbool.h>
#include <stdio.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <unistd.h>

#include "help.h"

#define REQUEST_LIMIT (16 * 1024)

static bool help_flag(const char *arg) {
    return !strcmp(arg, "--help") || !strcmp(arg, "-h");
}

static bool starts_with(const char *text, const char *prefix) {
    return strncmp(text, prefix, strlen(prefix)) == 0;
}

static int show_help(int count, char **topics) {
    if (count == 0) {
        fputs(overview, stdout);
        return 0;
    }
    if (count == 2 && ((!strcmp(topics[0], "app") && !strcmp(topics[1], "info")) ||
                       (!strcmp(topics[0], "storage") && (!strcmp(topics[1], "list") || !strcmp(topics[1], "info"))))) {
        count = 1;
    }
    bool permissions = !strcmp(topics[0], "permission");
    bool intents = !strcmp(topics[0], "intent");
    if (count > 2 || (count == 2 && !intents && !permissions)) {
        errx(2, "use android-cli help [TOPIC]");
    }
    const char *topic = topics[count - 1];
    if (!*topic) errx(2, "empty help topic");
    if (!permissions && starts_with(topic, "ACTION_")) topic += strlen("ACTION_");
    for (size_t i = 0; i < sizeof(help_topics) / sizeof(help_topics[0]); ++i) {
        const char *name = help_topics[i].name;
        const char *suffix = strrchr(name, '.');
        if (count == 2) {
            bool is_permission = starts_with(name, "android.permission.");
            if (!suffix || permissions != is_permission) continue;
        }
        if (!strcmp(name, topic) || (suffix && !strcmp(suffix + 1, topic))) {
            const char *text = help_topics[i].text;
            fputs(text, stdout);
            return 0;
        }
    }
    if (count == 1) {
        permissions = starts_with(topic, "android.permission.");
        intents = starts_with(topic, "android.intent.action.") || starts_with(topic, "android.settings.");
    }
    if (permissions || intents) {
        puts("此名称没有内置示例。请按以下通用格式使用，并查阅对应定义。");
        fputs(permissions ? permission_reference : intent_reference, stdout);
        return 0;
    }
    errx(2, "unknown help topic: %s (see android-cli help)", topic);
}

static ssize_t read_chunk(int fd, char *buffer, size_t size) {
    ssize_t count;
    do {
        count = read(fd, buffer, size);
    } while (count < 0 && errno == EINTR);
    if (count < 0) err(1, "read");
    return count;
}

static void write_all(int fd, const char *buffer, size_t size) {
    while (size > 0) {
        ssize_t written = write(fd, buffer, size);
        if (written < 0 && errno == EINTR) continue;
        if (written < 0) err(1, "write");
        if (written == 0) errx(1, "short write");
        buffer += written;
        size -= written;
    }
}

// Protocol v1: version and each argument are NUL-terminated. EOF ends the request.
static size_t encode_request(char *buffer, int argc, char **argv) {
    bool from_stdin = !strcmp(argv[1], "--stdin");
    memcpy(buffer, "1", 2);
    size_t used = 2;
    for (int i = from_stdin ? 2 : 1; i < argc; ++i) {
        size_t size = strlen(argv[i]) + 1;
        if (size > REQUEST_LIMIT - used) errx(2, "request exceeds 16 KiB");
        memcpy(buffer + used, argv[i], size);
        used += size;
    }
    if (from_stdin) {
        for (;;) {
            if (used == REQUEST_LIMIT) errx(2, "request exceeds 16 KiB");
            ssize_t count = read_chunk(STDIN_FILENO, buffer + used, REQUEST_LIMIT - used);
            if (count == 0) break;
            if (memchr(buffer + used, '\0', count)) errx(2, "stdin contains a NUL byte");
            used += count;
        }
        buffer[used++] = '\0';
    }
    return used;
}

static int read_reply(int fd) {
    // Read the status line first, then stream even large document replies.
    char header[2];
    size_t used = 0;
    while (used < sizeof(header)) {
        ssize_t count = read_chunk(fd, header + used, sizeof(header) - used);
        if (count == 0) errx(1, "missing bridge reply");
        used += count;
    }
    if ((header[0] != '0' && header[0] != '1') || header[1] != '\n') {
        errx(1, "invalid bridge status");
    }

    char buffer[4096];
    bool complete = false;
    ssize_t count;
    while ((count = read_chunk(fd, buffer, sizeof(buffer))) > 0) {
        write_all(STDOUT_FILENO, buffer, count);
        complete = buffer[count - 1] == '\n';
    }
    if (!complete) errx(1, "incomplete bridge reply");
    return header[0] - '0';
}

int main(int argc, char **argv) {
    if (argc == 1) return show_help(0, NULL);
    if (help_flag(argv[1]) || !strcmp(argv[1], "help")) {
        return show_help(argc - 2, argv + 2);
    }
    if (argc == 3 && help_flag(argv[2])) return show_help(1, argv + 1);
    if (argc == 4 && (!strcmp(argv[1], "app") || !strcmp(argv[1], "storage")) && help_flag(argv[3])) return show_help(2, argv + 1);

    char request[REQUEST_LIMIT];
    size_t size = encode_request(request, argc, argv);
    signal(SIGPIPE, SIG_IGN);
    int fd = socket(AF_UNIX, SOCK_STREAM | SOCK_CLOEXEC, 0);
    if (fd < 0) err(1, "socket");
    const struct sockaddr_un address = {
        .sun_family = AF_UNIX,
        .sun_path = "/run/debian-shell/android-cli.sock"
    };
    if (connect(fd, (const struct sockaddr *)&address, sizeof(address)) < 0) {
        err(1, "Android bridge unavailable. Open Debian Shell");
    }
    write_all(fd, request, size);
    if (shutdown(fd, SHUT_WR) < 0) err(1, "shutdown");
    int status = read_reply(fd);
    close(fd);
    return status;
}
