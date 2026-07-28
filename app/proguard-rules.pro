# Keep the detection core readable in stack traces — if this app ever misfires
# at 3am, a legible crash report matters more than a few KB.
-keep class dev.randylahey.seizureguard.detect.** { *; }
