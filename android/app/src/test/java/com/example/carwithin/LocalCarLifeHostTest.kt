package com.example.carwithin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalCarLifeHostTest {
    @Test
    fun automaticSelectionPreservesOppoAndExplicitSelectionCanOverrideIt() {
        val packages = setOf("com.oplus.ocar", "com.miui.carlink", "com.baidu.carlife")
        val hosts = LocalCarLifeHost.installed(packages::contains)
        assertEquals(LocalCarLifeHost.OPPO, LocalCarLifeHost.resolve(null, hosts))
        assertEquals(LocalCarLifeHost.XIAOMI, LocalCarLifeHost.resolve(LocalCarLifeHost.XIAOMI, hosts))
    }

    @Test
    fun missingPreferredHostFallsBackAndVivoRequiresBothPackages() {
        val packages = setOf("com.vivo.carlauncher", "com.baidu.carlife")
        val hosts = LocalCarLifeHost.installed(packages::contains)
        assertEquals(LocalCarLifeHost.BAIDU_CARLIFE, LocalCarLifeHost.resolve(LocalCarLifeHost.VIVO_JOVI, hosts))
        val withVivo = LocalCarLifeHost.installed((packages + "com.baidu.carlife.vivo")::contains)
        assertEquals(LocalCarLifeHost.VIVO_JOVI, LocalCarLifeHost.resolve(null, withVivo))
        assertNull(LocalCarLifeHost.resolve(null, emptyList()))
    }

    @Test
    fun honorAdapterIsNotUsedAsTheSamePhoneHost() {
        val onlyAdapter = setOf("com.baidu.carlife.honor")
        assertEquals(emptyList<LocalCarLifeHost>(), LocalCarLifeHost.installed(onlyAdapter::contains))
        assertEquals(true, LocalCarLifeHost.honorAdapterNeedsSeparateHost(onlyAdapter::contains))

        val withBaidu = onlyAdapter + "com.baidu.carlife"
        assertEquals(false, LocalCarLifeHost.honorAdapterNeedsSeparateHost(withBaidu::contains))
        assertEquals(LocalCarLifeHost.BAIDU_CARLIFE, LocalCarLifeHost.resolve(null,
            LocalCarLifeHost.installed(withBaidu::contains)))
    }

    @Test
    fun honorSetupDistinguishesManagerFromEnhancedComponent() {
        val manager = setOf("com.hihonor.auto")
        val both = manager + "com.baidu.carlife.honor"
        assertEquals(true, LocalCarLifeHost.needsHonorSetup(manager::contains))
        assertEquals(false, LocalCarLifeHost.needsHonorSetup(both::contains))
        assertEquals(false, LocalCarLifeHost.honorAdapterNeedsSeparateHost(both::contains))
        assertEquals(false, LocalCarLifeHost.needsHonorSetup(emptySet<String>()::contains))
    }

    @Test
    fun honorCarConnectIsVisibleButRequiresExplicitSelection() {
        val honor = setOf("com.hihonor.auto", "com.baidu.carlife.honor")
        val hosts = LocalCarLifeHost.installed(honor::contains)
        assertEquals(listOf(LocalCarLifeHost.HONOR), hosts)
        assertNull(LocalCarLifeHost.resolve(null, hosts))
        assertEquals(LocalCarLifeHost.HONOR, LocalCarLifeHost.resolve(LocalCarLifeHost.HONOR, hosts))

        val withBaidu = LocalCarLifeHost.installed((honor + "com.baidu.carlife")::contains)
        assertEquals(LocalCarLifeHost.BAIDU_CARLIFE, LocalCarLifeHost.resolve(null, withBaidu))
        assertEquals(LocalCarLifeHost.BAIDU_CARLIFE,
            LocalCarLifeHost.resolve(LocalCarLifeHost.HONOR, listOf(LocalCarLifeHost.BAIDU_CARLIFE)))
    }

    @Test
    fun protocolTraitsFollowTheVerifiedHostBehaviour() {
        // OPPO Car+ is the verified baseline: CarLife 4.0, all channels opened before the handshake.
        assertEquals(0, LocalCarLifeHost.OPPO.protocolMinor)
        assertEquals(false, LocalCarLifeHost.OPPO.defersChannels)
        assertEquals(false, LocalCarLifeHost.OPPO.officialDeviceInfo)
        // Xiaomi CarWith only opens VIDEO..DATA after the HU version and negotiates 4.1.
        assertEquals(1, LocalCarLifeHost.XIAOMI.protocolMinor)
        assertEquals(true, LocalCarLifeHost.XIAOMI.defersChannels)
        assertEquals(true, LocalCarLifeHost.XIAOMI.officialDeviceInfo)
    }

    @Test
    fun exactCanvasIsDeclaredPerHostRatherThanHardcodedAtCallSite() {
        // Downstream Baidu component maps a custom canvas back to 16:9 unless the option is sent.
        assertEquals(true, LocalCarLifeHost.BAIDU_CARLIFE.keepExactCanvas)
        assertEquals(true, LocalCarLifeHost.OPPO.keepExactCanvas)
        // Unverified hosts keep their previous behaviour; Xiaomi is covered by officialDeviceInfo.
        assertEquals(false, LocalCarLifeHost.VIVO_JOVI.keepExactCanvas)
        assertEquals(false, LocalCarLifeHost.HONOR.keepExactCanvas)
        assertEquals(false, LocalCarLifeHost.XIAOMI.keepExactCanvas)
        assertEquals(true, LocalCarLifeHost.XIAOMI.officialDeviceInfo)
    }
}
