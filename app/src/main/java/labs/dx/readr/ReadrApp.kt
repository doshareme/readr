package labs.dx.readr

import android.app.Application
import android.os.StrictMode
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class ReadrApp : Application() {
    override fun onCreate() {
        if (BuildConfig.DEBUG) {
            // Debug builds only: log where each stream, cursor, descriptor or native resource that
            // was never closed was opened ("A resource failed to call close/release" otherwise has
            // no stack). Logs only; nothing is killed.
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    .detectLeakedRegistrationObjects()
                    .penaltyLog()
                    .build()
            )
        }
        super.onCreate()
    }
}
