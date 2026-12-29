// Answers "what time is it?" with the real time plus the seconds in $STORY_CLOCK_FILE, reread five
// times a second so the clock can be moved while programs run. Preloaded (LD_PRELOAD) into the
// throwaway Postgres and backend. Only the wall clock changes: sleeps and timeouts are untouched.
#include <fcntl.h>
#include <stdlib.h>
#include <sys/syscall.h>
#include <sys/time.h>
#include <time.h>
#include <unistd.h>

static long offset_seconds(void) {
  static volatile long offset;
  static volatile long read_at = -1;
  struct timespec now;
  syscall(SYS_clock_gettime, CLOCK_MONOTONIC, &now);
  long fifths = now.tv_sec * 5 + now.tv_nsec / 200000000;
  if (fifths != read_at) {
    read_at = fifths;
    const char *path = getenv("STORY_CLOCK_FILE");
    int file = path ? open(path, O_RDONLY | O_CLOEXEC) : -1;
    if (file >= 0) {
      char text[32];
      ssize_t length = read(file, text, sizeof text - 1);
      close(file);
      // An empty read is the file being rewritten: keep the last value.
      if (length > 0) {
        text[length] = 0;
        offset = strtol(text, NULL, 10);
      }
    }
  }
  return offset;
}

int clock_gettime(clockid_t clock, struct timespec *out) {
  int result = syscall(SYS_clock_gettime, clock, out);
  if (result == 0 && (clock == CLOCK_REALTIME || clock == CLOCK_REALTIME_COARSE)) {
    out->tv_sec += offset_seconds();
  }
  return result;
}

int gettimeofday(struct timeval *restrict out, void *restrict zone) {
  (void)zone;
  struct timespec now;
  clock_gettime(CLOCK_REALTIME, &now);
  out->tv_sec = now.tv_sec;
  out->tv_usec = now.tv_nsec / 1000;
  return 0;
}

time_t time(time_t *out) {
  struct timespec now;
  clock_gettime(CLOCK_REALTIME, &now);
  if (out) *out = now.tv_sec;
  return now.tv_sec;
}
