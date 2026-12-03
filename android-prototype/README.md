# Android Goggles 3 proef

Dit is een eerste Android 16+ meet-app. Met de OTG-adapter aan de Goggles 3 herkent hij de DJI Android Open Accessory-verbinding van de telefoon, zonder een USB-poort te openen of commando's te sturen. Hij toont ook DJI USB-hostapparaten met ID `2ca3:0020` als die aanwezig zijn, en controleert welke H.264-encoders 1920×1080 op 60 fps ondersteunen. Een USB-aansluitmelding voor die ID opent de app en logt de gebeurtenis ook als het apparaat snel weer verdwijnt. Na toestemming voor schermopname codeert hij het telefoonscherm als H.264 en schrijft elke vijf seconden frametellingen naar logcat (`GogglesProbe`).

De app verstuurt nog geen beeld naar de goggles. De bestaande Windows-route vereist ook apparaatherkenning, service mode, een ontvanger op de Goggles 3, ADB en het Eyepiece-protocol. Stuur geen commando's naar een apparaat totdat de productidentiteit als Goggles 3 is bevestigd. De USB-ID alleen is niet voldoende.

Voor deze meet-app zijn Android SDK 36, JDK 17 en Gradle 8.13 nodig. Bouw met `gradle :app:assembleDebug` en installeer `app/build/outputs/apk/debug/app-debug.apk`. Plaats de USB-OTG-adapter aan de goggleskant. De Fold staat dan in Android Open Accessory-modus en de Goggles zijn USB-host. De eerdere proef met de Fold als host gaf op dit toestel een USB-overstroommelding; herhaal die aansluiting niet.
