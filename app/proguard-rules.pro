# MySQL Connector/J references optional classes (JMX, logging, etc.)
-dontwarn com.mysql.**
-dontwarn org.slf4j.**
-keep class com.mysql.** { *; }
-keep class com.pismo.messenger.data.** { *; }
