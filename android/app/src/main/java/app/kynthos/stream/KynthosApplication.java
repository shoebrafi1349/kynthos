package app.kynthos.stream;

import android.app.Application;
import android.widget.Toast;

import app.kynthos.stream.profiles.ProfilesManager;

public class KynthosApplication extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        app.kynthos.home.KynthosConfig.installNetworkCheck(this);
        app.kynthos.home.OnlyTv.install(this);
        app.kynthos.home.AppVisible.install(this);
        ProfilesManager profilesManager = ProfilesManager.getInstance();
        if (!profilesManager.load(this)) {
            Toast.makeText(this, R.string.profile_manager_failed_to_load, Toast.LENGTH_LONG).show();
        }
    }
}