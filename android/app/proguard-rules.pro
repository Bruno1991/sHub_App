# MapLibre (JNI)
-keep class org.maplibre.** { *; }
-dontwarn org.maplibre.**

# Mantém número de linha nos relatórios de falha
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
