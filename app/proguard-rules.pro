# R8 rules for the `fast` and `release` build types (on top of proguard-android-optimize.txt and the consumer
# rules that Room, kotlinx.serialization, navigation-compose and Compose ship in their AARs).
# Add a keep rule only for a failure seen on the device, with a comment saying why.

# Readable stack traces matter more than APK size for this app: keep names, and keep
# file names and line numbers (R8 still optimises: inlining, class merging, dead code removal).
-dontobfuscate
-keepattributes SourceFile,LineNumberTable
