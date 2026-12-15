package com.fongmi.android.tv.utils;

import android.content.Context;
import android.os.Build;
import android.os.Process;
import android.os.UserManager;

public final class UserUtil {

    static final int PER_USER_RANGE = 100_000;
    static final int USER_SYSTEM = 0;

    private UserUtil() {
    }

    public static boolean isHeadlessSystemUser(Context context) {
        if (context == null) return false;
        boolean headlessMode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && UserManager.isHeadlessSystemUserMode();
        boolean systemUser = isSystemUser(context);
        return isHeadlessSystemUser(headlessMode, systemUser);
    }

    static boolean isHeadlessSystemUser(boolean headlessSystemUserMode, boolean systemUser) {
        return headlessSystemUserMode && systemUser;
    }

    static boolean isSystemUserUid(int uid) {
        return uid >= 0 && (uid / PER_USER_RANGE) == USER_SYSTEM;
    }

    private static boolean isSystemUser(Context context) {
        UserManager userManager = (UserManager) context.getSystemService(Context.USER_SERVICE);
        if (userManager != null) return userManager.isSystemUser();
        return isSystemUserUid(Process.myUid());
    }
}
