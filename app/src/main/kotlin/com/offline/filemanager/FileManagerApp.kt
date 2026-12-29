package com.offline.filemanager

import android.app.Application
import com.offline.filemanager.platform.FileSystemGateway
import com.offline.filemanager.platform.RustFileSystemGateway
import com.offline.filemanager.platform.StorageRoot

class FileManagerApp : Application() {
    /** Process-wide gateway: owns the bounded directory cache and search index. */
    val gateway: FileSystemGateway by lazy {
        RustFileSystemGateway(StorageRoot.resolve())
    }
}
