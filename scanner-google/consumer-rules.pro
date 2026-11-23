# Loaded only when the caller selects GOOGLE; retain its name and constructor in R8 builds.
-keep class com.smartscanner.google.GoogleRecognitionBackend { public <init>(); }
