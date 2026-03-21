package com.example.njuportal

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request

class MainActivity : AppCompatActivity() {
    // 新增：Wi-Fi状态变化监听器
    private val wifiStateReceiver =
            object : android.content.BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: android.content.Intent?) {
                    val action = intent?.action
                    if (action == android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION ||
                                    action == android.net.ConnectivityManager.CONNECTIVITY_ACTION
                    ) {
                        val ssid = getCurrentSsid()
                        if (ssid == "NJU-WLAN") {
                            showStatus("已连接 NJU-WLAN，正在自动登录…")
                            autoLoginIfPossible()
                        }
                    }
                }
            }
    // 检查凭据是否有效
    private fun hasValidCredentials(): Boolean {
        val (user, pass) = Prefs.loadCredentials(this)
        return !user.isNullOrEmpty() && !pass.isNullOrEmpty()
    }

    // 统一切换登录/退出按钮状态
    private fun setLoginLogoutEnabled(loginEnabled: Boolean, logoutEnabled: Boolean) {
        btnLogin.isEnabled = loginEnabled
        btnLogout.isEnabled = logoutEnabled
    }
    // 权限和Wi-Fi/位置检测工具方法
    private fun getWifiDetectionReason(): String {
        if (!hasLocationPermission()) return "未授予定位权限，无法识别 Wi-Fi。"
        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        if (wifiManager?.isWifiEnabled == false) return "Wi-Fi 未开启。"
        val locationEnabled =
                try {
                    val locationMode =
                            Settings.Secure.getInt(contentResolver, Settings.Secure.LOCATION_MODE)
                    locationMode != Settings.Secure.LOCATION_MODE_OFF
                } catch (e: Exception) {
                    false
                }
        if (!locationEnabled) return "定位服务未开启，无法识别 Wi-Fi。"
        return "无法识别当前 Wi-Fi。"
    }
    // 统一UI状态提示
    private fun showStatus(message: String) {
        txtStatus.text = message
    }

    private lateinit var editUsername: EditText
    private lateinit var editPassword: EditText
    private lateinit var btnLogin: Button
    private lateinit var btnLogout: Button
    private lateinit var txtStatus: TextView

    private val REQ_PERMISSIONS = 1001

    // 防止自动登录重复触发
    private var autoLoginAlreadyTried = false
    private var wifiReceiverRegistered = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        editUsername = findViewById(R.id.editUsername)
        editPassword = findViewById(R.id.editPassword)
        btnLogin = findViewById(R.id.btnLogin)
        btnLogout = findViewById(R.id.btnLogout)
        txtStatus = findViewById(R.id.txtStatus)

        ensurePermissions()

        btnLogin.setOnClickListener {
            doLogin(auto = false)
        }

        btnLogout.setOnClickListener { doLogout() }

        // 注册 Wi-Fi 状态变化监听器
        val filter = android.content.IntentFilter()
        filter.addAction(android.net.wifi.WifiManager.NETWORK_STATE_CHANGED_ACTION)
        filter.addAction(android.net.ConnectivityManager.CONNECTIVITY_ACTION)
        androidx.core.content.ContextCompat.registerReceiver(
                this,
                wifiStateReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED
        )
        wifiReceiverRegistered = true
    }
    // 新增：注销 Wi-Fi 状态变化监听器，防止泄漏
    override fun onDestroy() {
        if (wifiReceiverRegistered) {
            unregisterReceiver(wifiStateReceiver)
            wifiReceiverRegistered = false
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()

        // 只有在「有定位权限 + 能读到 SSID 且确实是 NJU-WLAN」的情况下，才做传统自动登录
        if (hasLocationPermission()) {
            val ssid = getCurrentSsid()
            if (ssid == "NJU-WLAN") {
                showStatus("已连接 NJU-WLAN，正在自动登录…")
                autoLoginIfPossible()
            }
        }
    }

    // ─────────────────────────────
    // 1. 只申请位置权限（用于读取 SSID）
    // ─────────────────────────────
    private fun ensurePermissions() {
        if (!hasLocationPermission()) {
            ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.ACCESS_FINE_LOCATION),
                    REQ_PERMISSIONS
            )
        } else {
            afterPermissionsReady()
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
            requestCode: Int,
            permissions: Array<out String>,
            grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            val granted =
                    grantResults.isNotEmpty() &&
                            grantResults[0] == PackageManager.PERMISSION_GRANTED

            if (granted) {
                afterPermissionsReady()
            } else {
                // 情况 ②：用户拒绝定位权限
                showStatus("未授予定位权限，正在检查网络…")

                val (savedUser, savedPass) = Prefs.loadCredentials(this)
                savedUser?.let { editUsername.setText(it) }
                savedPass?.let { editPassword.setText(it) }
                if (!savedUser.isNullOrEmpty() && !savedPass.isNullOrEmpty()) {
                    setCredentialsEditable(false)
                }

                // 无法检测 Wi-Fi 场景下的自动登录逻辑
                maybeAutoLoginWithoutWifiCheck()
            }
        }
    }

    // 合并 EditText 可编辑状态切换
    private fun setEditTextEditable(edit: EditText, editable: Boolean) {
        edit.isEnabled = editable
        edit.setTextIsSelectable(editable)
        edit.isLongClickable = editable
        if (editable) {
            edit.setOnLongClickListener(null)
            edit.customSelectionActionModeCallback = null
        } else {
            edit.setOnLongClickListener { true }
            edit.customSelectionActionModeCallback =
                    object : android.view.ActionMode.Callback {
                        override fun onCreateActionMode(
                                mode: android.view.ActionMode?,
                                menu: android.view.Menu?
                        ) = false
                        override fun onPrepareActionMode(
                                mode: android.view.ActionMode?,
                                menu: android.view.Menu?
                        ) = false
                        override fun onActionItemClicked(
                                mode: android.view.ActionMode?,
                                item: android.view.MenuItem?
                        ) = false
                        override fun onDestroyActionMode(mode: android.view.ActionMode?) {}
                    }
        }
    }

    private fun setCredentialsEditable(editable: Boolean) {
        setEditTextEditable(editUsername, editable)
        setEditTextEditable(editPassword, editable)
    }

    // ─────────────────────────────
    // 2. 权限到位 → 检查 Wi-Fi + 自动认证 / 无法检测时走特殊逻辑
    // ─────────────────────────────
    private fun afterPermissionsReady() {
        // 预填已有的账号密码
        val (savedUser, savedPass) = Prefs.loadCredentials(this)
        savedUser?.let { editUsername.setText(it) }
        savedPass?.let { editPassword.setText(it) }

        // 如果有已保存账号，默认不允许编辑
        if (!savedUser.isNullOrEmpty() && !savedPass.isNullOrEmpty()) {
            setCredentialsEditable(false)
        }

        val wifiManager = applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val ssid = getCurrentSsid()

        if (wifiManager?.isWifiEnabled == false) {
            showStatus("Wi-Fi 未开启，请先打开。")
            openWifiPanel()
            return
        }

        when {
            ssid == "NJU-WLAN" -> {
                showStatus("已连接 NJU-WLAN，正在自动登录…")
                autoLoginIfPossible()
            }
            ssid != null -> {
                showStatus("当前 Wi-Fi：$ssid\n请连接 NJU-WLAN。")
                showWifiHintDialog()
            }
            else -> {
                showStatus("无法识别当前 Wi-Fi，正在检查网络…")
                maybeAutoLoginWithoutWifiCheck()
            }
        }
    }

    private fun autoLoginIfPossible() {
        if (autoLoginAlreadyTried) return
        autoLoginAlreadyTried = true

        if (hasValidCredentials()) {
            doLogin(auto = true)
        } else {
            showStatus("已连接 NJU-WLAN，请输入用户名和密码。")
        }
    }

    // ─────────────────────────────
    // 3. 无法检测 Wi-Fi 场景下：是否需要自动登录？
    // ─────────────────────────────
    private fun enterManualConfirmMode(message: String? = null) {
        showStatus(message ?: "无法识别当前网络。\n请确认已连接 NJU-WLAN。")
    }

    private fun checkInternetReachable(callback: (Boolean) -> Unit) {
        Thread {
                    val reachable =
                            try {
                                val client =
                                        OkHttpClient.Builder()
                                                .connectTimeout(600, TimeUnit.MILLISECONDS)
                                                .readTimeout(400, TimeUnit.MILLISECONDS)
                                                .build()

                                val request =
                                        Request.Builder().url("https://www.gitee.com").get().build()

                                val resp = client.newCall(request).execute()
                                val ok = resp.isSuccessful
                                resp.close()
                                ok
                            } catch (e: Exception) {
                                false
                            }

                    runOnUiThread { callback(reachable) }
                }
                .start()
    }

    // 情况 ① / ②：无法可靠检测当前是否为 NJU-WLAN 时调用：
    private fun maybeAutoLoginWithoutWifiCheck() {
        val (user, pass) = Prefs.loadCredentials(this)

        val reason = getWifiDetectionReason()

        // 如果没有凭据 或 自动登录已经尝试过 → 无需自动处理
        if (user.isNullOrEmpty() || pass.isNullOrEmpty() || autoLoginAlreadyTried) {
            enterManualConfirmMode("$reason\n请确认已连接 NJU-WLAN。")
            return
        }

        // 标记已尝试
        autoLoginAlreadyTried = true
        showStatus("正在检测网络…")

        checkInternetReachable { reachable ->
            if (reachable) {
                enterManualConfirmMode(
                        "当前网络已可上网，无需自动登录。"
                )
            } else {
                showStatus("网络未连通，正在自动登录…")
                editUsername.setText(user)
                editPassword.setText(pass)
                doLogin(auto = true)
            }
        }
    }

    // ─────────────────────────────
    // 4. 登录逻辑（含 Wi-Fi 检查 + 自动登录失败后的提示）
    // ─────────────────────────────
    private fun doLogin(auto: Boolean) {
        val ssid = getCurrentSsid()
        val canCheckWifi = hasLocationPermission() && ssid != null

        // 能确定 SSID 且不是 NJU-WLAN → 拦截
        if (canCheckWifi && ssid != "NJU-WLAN") {
            btnLogin.isEnabled = true
            showStatus("当前 Wi-Fi：$ssid\n请先连接 NJU-WLAN。")
            if (!auto) {
                Toast.makeText(this, "请先连接 NJU-WLAN。", Toast.LENGTH_LONG).show()
                showWifiHintDialog()
            }
            return
        }

        // 无法确定 SSID（情况 ① / ②）→ 提醒用户自己确认 Wi-Fi
        if (!canCheckWifi) {
            showStatus("无法识别当前 Wi-Fi，请确认已连接 NJU-WLAN。")
        }

        val username = editUsername.text.toString().trim()
        val password = editPassword.text.toString().trim()

        if (username.isEmpty() || password.isEmpty()) {
            if (!auto) {
                Toast.makeText(this, "请输入用户名和密码。", Toast.LENGTH_SHORT).show()
            }
            return
        }

        setLoginLogoutEnabled(false, btnLogout.isEnabled)
        showStatus(if (auto) "自动登录中…" else "正在登录…")

        PortalClient.login(username, password) { success, msg ->
            runOnUiThread {
                btnLogin.isEnabled = true
                val proxyErrorMsg = "网络返回为空，可能是代理导致，请关闭代理服务器后重试"
                val mobileDataErrorMsg = "Unable to resolve host \"p2.nju.edu.cn\": No address associated with hostname"
                val ssid = getCurrentSsid()

                if (!success && msg == proxyErrorMsg) {
                    showStatus("网络异常，请关闭代理后重试。")
                    AlertDialog.Builder(this)
                        .setTitle("网络异常")
                        .setMessage("可能存在代理，请关闭后重试。")
                        .setPositiveButton("确定", null)
                        .show()
                    setCredentialsEditable(true)
                    return@runOnUiThread
                }

                // 新增：捕捉数据流量导致的认证失败
                if (!success && msg.contains(mobileDataErrorMsg) && ssid == "NJU-WLAN") {
                    showStatus("请关闭移动数据后再登录。")
                    Toast.makeText(this, "请关闭移动数据后重试。", Toast.LENGTH_LONG).show()
                    AlertDialog.Builder(this)
                        .setTitle("关闭移动数据")
                        .setMessage("检测到移动数据已开启，请关闭后再登录。")
                        .setPositiveButton("去关闭") { _, _ -> openWifiPanel() }
                        .setNegativeButton("取消", null)
                        .show()
                    setCredentialsEditable(true)
                    return@runOnUiThread
                }

                if (success) {
                    Prefs.saveCredentials(this, username, password)
                    setCredentialsEditable(false)
                    if (auto) btnLogin.isEnabled = false
                    if (!auto) autoLoginAlreadyTried = false
                    showStatus(if (auto) "自动登录成功" else "登录成功")
                    Toast.makeText(this, if (auto) "自动登录成功" else "登录成功", Toast.LENGTH_LONG).show()
                } else {
                    if (auto) {
                        val canCheckWifi = hasLocationPermission() && ssid != null
                        if (!canCheckWifi) {
                            // 无法检测Wi-Fi时，自动认证失败只提示用户自行确认Wi-Fi，并说明原因
                            val reason = getWifiDetectionReason()
                            txtStatus.text = "$reason\n请确认已连接 NJU-WLAN 后手动登录。"
                        } else {
                            // 能检测Wi-Fi时，仍显示具体失败消息
                            txtStatus.text = "自动登录失败：$msg\n请手动重试。"
                        }
                    } else {
                        setCredentialsEditable(true)
                        showStatus("登录失败：$msg")
                        Toast.makeText(this, "登录失败：$msg", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    // ─────────────────────────────
    // 5. 退出登录（Wi-Fi 检查 + 凭据检查）
    // ─────────────────────────────
    private fun doLogout() {
        val ssid = getCurrentSsid()
        val canCheckWifi = hasLocationPermission() && ssid != null

        // 能确定 SSID 且不是 NJU-WLAN → 不执行退出
        if (canCheckWifi && ssid != "NJU-WLAN") {
            showStatus("当前 Wi-Fi：$ssid\n请连接 NJU-WLAN 后再退出。")
            Toast.makeText(this, "请连接 NJU-WLAN 后再退出。", Toast.LENGTH_SHORT).show()
            return
        }

        // 无法确定 SSID → 提醒用户自己确认 Wi-Fi，但继续尝试退出
        if (!canCheckWifi) {
            showStatus("无法识别当前 Wi-Fi，继续尝试退出…")
        }

        if (!hasValidCredentials()) {
            showStatus("未保存账号信息。")
            return
        }

        setLoginLogoutEnabled(btnLogin.isEnabled, false)
        showStatus("正在退出…")

        PortalClient.logout { success, msg ->
            runOnUiThread {
                btnLogout.isEnabled = true

                if (success) {
                    Prefs.clearCredentials(this)
                    editUsername.setText("")
                    editPassword.setText("")
                    setCredentialsEditable(true)

                    btnLogin.isEnabled = true
                    autoLoginAlreadyTried = false

                    showStatus("已退出并清除本地账号。")
                    Toast.makeText(this, "已退出", Toast.LENGTH_SHORT).show()
                } else {
                    showStatus("退出失败：$msg")
                    Toast.makeText(this, "退出失败：$msg", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ─────────────────────────────
    // 6. 读取当前 SSID（<unknown ssid> 视为无法检测）
    // ─────────────────────────────
    @SuppressLint("MissingPermission")
    private fun getCurrentSsid(): String? {
        return try {
            val wifiManager =
                    applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                            ?: return null
            val info = wifiManager.connectionInfo ?: return null
            val raw = info.ssid ?: return null
            val cleaned = raw.replace("\"", "")

            if (cleaned.equals("<unknown ssid>", ignoreCase = true) || cleaned.isEmpty()) {
                null
            } else {
                cleaned
            }
        } catch (_: SecurityException) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun showWifiHintDialog() {
        AlertDialog.Builder(this)
                .setTitle("连接 NJU-WLAN")
                .setMessage(
                        "当前未连接 NJU-WLAN。\n点击“去连接”打开 Wi-Fi 设置。"
                )
                .setPositiveButton("去连接") { _, _ -> openWifiPanel() }
                .setNegativeButton("取消", null)
                .show()
    }

    // ─────────────────────────────
    // 7. 打开系统 Wi-Fi 面板 / Wi-Fi 设置
    // ─────────────────────────────
    private fun openWifiPanel() {
        try {
            val intent = android.content.Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            startActivity(intent)
        } catch (e: Exception) {
            val intent = android.content.Intent(Settings.ACTION_WIFI_SETTINGS)
            startActivity(intent)
        }
    }
}
