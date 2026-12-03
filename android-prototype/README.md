# Android Goggles 3 proef

Dit is een eerste Android 16+ meet-app voor de telefoon als USB-host. Hij herkent DJI USB-apparaten met ID `2ca3:0020`, toont de productnaam en interfaces en controleert welke H.264-encoders 1920×1080 op 60 fps ondersteunen. Na toestemming voor schermopname codeert hij het telefoonscherm als H.264 en schrijft elke vijf seconden frametellingen naar logcat (`GogglesProbe`).

De app verstuurt nog geen beeld naar de goggles. De bestaande Windows-route vereist ook apparaatherkenning, service mode, een ontvanger op de Goggles 3, ADB en het Eyepiece-protocol. Stuur geen commando's naar een apparaat totdat de productidentiteit als Goggles 3 is bevestigd. De USB-ID alleen is niet voldoende.

Voor deze meet-app zijn Android SDK 36, JDK 17 en Gradle 8.13 nodig. Bouw met `gradle :app:assembleDebug` en installeer `app/build/outputs/apk/debug/app-debug.apk`. Gebruik een USB-OTG-adapter tussen telefoon en goggles; controleer dat Android de telefoon als USB-host toont.
