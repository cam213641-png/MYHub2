plugins{id("com.android.application");id("org.jetbrains.kotlin.android")}
val iconFile = rootProject.file("icon.png")
if (iconFile.exists()) {
 val rd = file("src/main/res/mipmap-nodpi"); rd.mkdirs()
 iconFile.copyTo(File(rd, "ic_launcher.png"), overwrite = true)
}
android{
 namespace="com.myhub.app";compileSdk=34
 defaultConfig{applicationId="com.myhub.app";minSdk=24;targetSdk=34;versionCode=7;versionName="2.5"}
 signingConfigs{create("mine"){storeFile=rootProject.file("keystore.p12");storePassword="android";keyAlias="myhub";keyPassword="android";storeType="pkcs12"}}
 buildTypes{getByName("debug"){signingConfig=signingConfigs.getByName("mine")}}
 compileOptions{sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17}
 kotlinOptions{jvmTarget="17"}
}
