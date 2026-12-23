# Apache POI references optional desktop JDK packages unused by our model-only readers.
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn java.lang.management.**
-dontwarn javax.management.**
-dontwarn javax.naming.**
-dontwarn javax.xml.stream.**
-dontwarn org.apache.logging.log4j.**
-dontwarn org.apache.poi.hslf.usermodel.HSLFSlideShowImpl
-dontwarn org.apache.poi.util.DefaultTempFileCreationStrategy

# Preserve Log4j API / POI service providers accessed reflectively.
-keep class org.apache.logging.log4j.util.** { *; }
-keep class org.apache.poi.extractor.** { *; }
