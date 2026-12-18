package com.irlovitt.shifttv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** App-wide state the activity can also reach (remote keys, screen wake). */
class ShiftState(private val store: Store, private val context: android.content.Context) {
    var profiles by mutableStateOf(store.loadProfiles())
        private set
    var activeProfileId by mutableStateOf(store.activeProfileId(profiles))
        private set
    init { ProfileData.setActive(activeProfileId) }
    var pickerOnWake by mutableStateOf(store.pickerOnWake())
        private set
    var arrangement by mutableStateOf(store.loadArrangement(activeProfileId))
        private set
    var layout by mutableStateOf(store.loadLayout(activeProfileId))
        private set
    var statsOverlay by mutableStateOf(store.statsOverlay())
        private set
    var navSounds by mutableStateOf(store.navSounds())
        private set

    fun updateNavSounds(value: Boolean) {
        navSounds = value
        store.setNavSounds(value)
    }

    var showPicker by mutableStateOf(false)
    var panelOpen by mutableStateOf(false)
    var editorOpen by mutableStateOf(false)
    var networkOpen by mutableStateOf(false)
    var controllersOpen by mutableStateOf(false)
    var dataOpen by mutableStateOf(false)
    var advancedOpen by mutableStateOf(false)
    /** The Advanced menu item last opened, so Back lands on it again. */
    var advancedEntry by mutableStateOf("shift")
    /** Bumped when Shift comes back to the front, so Home picks up new Continue items. */
    var homeRefresh by mutableStateOf(0)
    /** Why the last Shift TV update stopped (canceled, timed out, refused), shown in the Quick panel. */
    var updateNote by mutableStateOf<String?>(null)
    /** Bumped when the Home button brings Shift back, so it lands on the Home tab. */
    var homePressed by mutableStateOf(0)
    /** Tabs the viewer chose to hide (by name); Home always shows. */
    /** Space kept free at the screen's sides, for TVs that cut off the edges (overscan). */
    var screenMargin by mutableStateOf(store.screenMargin())
    fun changeScreenMargin(v: Int) { screenMargin = v.coerceIn(0, 160); store.setScreenMargin(screenMargin) }
    var hiddenTabs by mutableStateOf(store.hiddenTabs())
        private set
    fun setTabHidden(name: String, hidden: Boolean) {
        hiddenTabs = if (hidden) hiddenTabs + name else hiddenTabs - name
        store.setHiddenTabs(hiddenTabs)
    }
    var lastCrash by mutableStateOf<String?>(null)

    /** A newer Shift build found on GitHub, or null when up to date. */
    var update by mutableStateOf<UpdateInfo?>(null)
    /** Download progress 0-100 while updating, or null. */
    var updateProgress by mutableStateOf<Int?>(null)

    /** The last remote button Shift received, shown in the quick panel's button test. */
    var lastKey by mutableStateOf<String?>(null)

    var blockedApps by mutableStateOf(store.blockedApps())
        private set

    /** Saves the blocked list; the caller then applies it with FirewallVpnService.apply. */
    fun setBlocked(packageName: String, blocked: Boolean) {
        blockedApps = if (blocked) blockedApps + packageName else blockedApps - packageName
        store.setBlockedApps(blockedApps)
    }

    val activeProfile: Profile get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.first()

    fun maybeShowPicker() {
        if (pickerOnWake && profiles.size > 1) showPicker = true
    }

    // Parental controls.
    var hasPin by mutableStateOf(store.pinHash() != null)
        private set
    /** A PIN prompt waiting on screen: why, and what happens once the right PIN is entered. */
    var pinPrompt by mutableStateOf<Pair<String, () -> Unit>?>(null)

    private fun hash(pin: String, salt: String): String {
        val f = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val key = f.generateSecret(javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt.toByteArray(), 120_000, 256)).encoded
        return key.joinToString("") { "%02x".format(it) }
    }

    fun setPin(pin: String?) {
        if (pin == null) { store.setPinHash(null); hasPin = false; return }
        val salt = java.util.UUID.randomUUID().toString()
        store.setPinHash(salt + ":" + hash(pin, salt)); hasPin = true
    }

    fun checkPin(pin: String): Boolean {
        val saved = store.pinHash() ?: return true
        val salt = saved.substringBefore(':')
        return java.security.MessageDigest.isEqual(hash(pin, salt).toByteArray(), saved.substringAfter(':').toByteArray())
    }

    /** Runs [action] right away, or after the parental PIN when [needed] and a PIN is set. */
    fun withPin(reason: String, needed: Boolean = true, action: () -> Unit) {
        if (!needed || !hasPin) action() else pinPrompt = reason to action
    }

    /** For settings and home changes: kids profiles need the PIN. */
    fun guarded(reason: String, action: () -> Unit) = withPin(reason, activeProfile.kids, action)

    /** Switching profile: locked profiles need the PIN. */
    fun requestSwitch(id: String) {
        val target = profiles.firstOrNull { it.id == id } ?: return
        withPin("Enter the PIN to open ${target.name}", target.locked && id != activeProfileId) { switchProfile(id) }
    }

    fun updateProfile(p: Profile) {
        profiles = profiles.map { if (it.id == p.id) p else it }
        store.saveProfiles(profiles)
    }

    fun switchProfile(id: String) {
        activeProfileId = id
        store.setActiveProfileId(id)
        ProfileData.setActive(id)
        arrangement = store.loadArrangement(id)
        layout = store.loadLayout(id)
        showPicker = false
    }

    fun addProfile(name: String) {
        val profile = Profile(Store.newId(), name.trim().ifEmpty { "Profile ${profiles.size + 1}" }, profiles.size % AVATAR_COLORS.size)
        profiles = profiles + profile
        store.saveProfiles(profiles)
        switchProfile(profile.id)
    }

    fun removeActiveProfile() {
        if (profiles.size <= 1) return
        val removed = activeProfileId
        profiles = profiles.filterNot { it.id == removed }
        store.saveProfiles(profiles)
        store.removeArrangement(removed)
        store.removeLayout(removed)
        ProfileData.wipe(context, removed)
        switchProfile(profiles.first().id)
    }

    fun updatePickerOnWake(value: Boolean) {
        pickerOnWake = value
        store.setPickerOnWake(value)
    }

    fun updateArrangement(a: Arrangement) {
        arrangement = a
        store.saveArrangement(activeProfileId, a)
    }

    fun updateLayout(l: HomeLayout) {
        layout = l
        store.saveLayout(activeProfileId, l)
    }

    fun updateStatsOverlay(value: Boolean) {
        statsOverlay = value
        store.setStatsOverlay(value)
    }
}
