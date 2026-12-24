# kotlinx.serialization ships its own rules; these keep the DTO serializers explicitly, as the docs suggest.
-keepclassmembers @kotlinx.serialization.Serializable class ink.music.** { *** Companion; }
-keepclasseswithmembers class ink.music.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class ink.music.**$$serializer { *; }
# Readable crash traces from testers
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
