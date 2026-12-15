package com.fongmi.android.tv.utils;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class UserUtilTest {

    @Test
    public void headlessSystemUserDetectionProtectsUserZeroOnlyInHeadlessMode() {
        assertTrue(UserUtil.isHeadlessSystemUser(true, true));
        assertFalse(UserUtil.isHeadlessSystemUser(true, false));
        assertFalse(UserUtil.isHeadlessSystemUser(false, true));
        assertFalse(UserUtil.isHeadlessSystemUser(false, false));

        assertTrue(UserUtil.isSystemUserUid(10123));
        assertFalse(UserUtil.isSystemUserUid(1010123));
        assertFalse(UserUtil.isSystemUserUid(-1));
    }
}
