#define EXPORT(name) __attribute__((export_name(#name)))
int secret_syscall(int);
EXPORT(f) int f(int x) { return secret_syscall(x); }
