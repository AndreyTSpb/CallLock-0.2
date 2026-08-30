# Ресиверы и сервис объявлены в манифесте — их имена трогать нельзя.
-keep class ru.enot.calllock.LockAdminReceiver { *; }
-keep class ru.enot.calllock.PhoneStateReceiver { *; }
-keep class ru.enot.calllock.BootReceiver { *; }
-keep class ru.enot.calllock.CallGuardService { *; }
-keep class ru.enot.calllock.MainActivity { *; }
