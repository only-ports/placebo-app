# The core finds these functions by name, and the last one it calls itself.
-keep class io.github.onlyports.placebo.Core { native <methods>; boolean mayEnter(int, byte[], int, byte[], int); }
