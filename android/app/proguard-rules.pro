# 家视 HomeTV 混淆规则（当前 release 暂未开启压缩，预留序列化模型保护）
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.hometv.app.model.**$$serializer { *; }
-keepclassmembers class com.hometv.app.model.** {
    *** Companion;
}
-keepclasseswithmembers class com.hometv.app.model.** {
    kotlinx.serialization.KSerializer serializer(...);
}
