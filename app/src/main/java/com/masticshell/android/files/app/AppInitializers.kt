/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package com.masticshell.android.files.app

import android.os.AsyncTask
import android.os.Build
import android.webkit.WebView
import jcifs.context.SingletonContext
import com.masticshell.android.files.BuildConfig
import com.masticshell.android.files.coil.initializeCoil
import com.masticshell.android.files.filejob.fileJobNotificationTemplate
import com.masticshell.android.files.ftpserver.ftpServerServiceNotificationTemplate
import com.masticshell.android.files.hiddenapi.HiddenApi
import com.masticshell.android.files.logging.AppLogStore
import com.masticshell.android.files.provider.FileSystemProviders
import com.masticshell.android.files.settings.Settings
import com.masticshell.android.files.storage.FtpServerAuthenticator
import com.masticshell.android.files.storage.SftpServerAuthenticator
import com.masticshell.android.files.storage.SmbServerAuthenticator
import com.masticshell.android.files.storage.StorageVolumeListLiveData
import com.masticshell.android.files.storage.WebDavServerAuthenticator
import com.masticshell.android.files.theme.custom.CustomThemeHelper
import com.masticshell.android.files.theme.night.NightModeHelper
import java.util.Properties
import com.masticshell.android.files.provider.ftp.client.Client as FtpClient
import com.masticshell.android.files.provider.sftp.client.Client as SftpClient
import com.masticshell.android.files.provider.smb.client.Client as SmbClient
import com.masticshell.android.files.provider.webdav.client.Client as WebDavClient

val appInitializers = listOf(
    ::initializeLocalLogging,
    ::disableHiddenApiChecks,
    ::initializeWebViewDebugging,
    ::initializeCoil,
    ::initializeFileSystemProviders,
    ::upgradeApp,
    ::initializeLiveDataObjects,
    ::initializeCustomTheme,
    ::initializeNightMode,
    ::createNotificationChannels
)

private fun initializeLocalLogging() {
    AppLogStore.initialize(application, isPdfProcess = false)
}

private fun disableHiddenApiChecks() {
    HiddenApi.disableHiddenApiChecks()
}

private fun initializeWebViewDebugging() {
    if (BuildConfig.DEBUG) {
        WebView.setWebContentsDebuggingEnabled(true)
    }
}

private fun initializeFileSystemProviders() {
    FileSystemProviders.install()
    FileSystemProviders.overflowWatchEvents = true
    // SingletonContext.init() calls NameServiceClientImpl.initCache() which connects to network.
    AsyncTask.THREAD_POOL_EXECUTOR.execute {
        SingletonContext.init(
            Properties().apply {
                setProperty("jcifs.netbios.cachePolicy", "0")
                setProperty("jcifs.smb.client.maxVersion", "SMB1")
            }
        )
    }
    FtpClient.authenticator = FtpServerAuthenticator
    SftpClient.authenticator = SftpServerAuthenticator
    SmbClient.authenticator = SmbServerAuthenticator
    WebDavClient.authenticator = WebDavServerAuthenticator
}

private fun initializeLiveDataObjects() {
    // Force initialization of LiveData objects so that it won't happen on a background thread.
    StorageVolumeListLiveData.value
    Settings.FILE_LIST_DEFAULT_DIRECTORY.value
}

private fun initializeCustomTheme() {
    CustomThemeHelper.initialize(application)
}

private fun initializeNightMode() {
    NightModeHelper.initialize(application)
}

private fun createNotificationChannels() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        notificationManager.createNotificationChannels(
            listOf(
                backgroundActivityStartNotificationTemplate.channelTemplate,
                fileJobNotificationTemplate.channelTemplate,
                ftpServerServiceNotificationTemplate.channelTemplate
            ).map { it.create(application) }
        )
    }
}
