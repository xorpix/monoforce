Off-device tests for the pixel logic (run after ./build.sh):
  javac -cp build/classes -d test/out test/*.java
  java -cp test/out:build/classes:/usr/lib/android-sdk/platforms/android-23/android.jar LegacyTest
  java -cp test/out:build/classes:/usr/lib/android-sdk/platforms/android-23/android.jar ProcessTest
ProcessTest prints USED/skip, probe values (255 = ink, 0 = background) and the decision text
that also goes to the LSPosed log.
