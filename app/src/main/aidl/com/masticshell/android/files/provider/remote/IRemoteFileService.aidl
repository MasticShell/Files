package com.masticshell.android.files.provider.remote;

import com.masticshell.android.files.provider.remote.IRemoteFileSystem;
import com.masticshell.android.files.provider.remote.IRemoteFileSystemProvider;
import com.masticshell.android.files.provider.remote.IRemotePosixFileAttributeView;
import com.masticshell.android.files.provider.remote.IRemotePosixFileStore;
import com.masticshell.android.files.provider.remote.ParcelableObject;

interface IRemoteFileService {
    IRemoteFileSystemProvider getRemoteFileSystemProviderInterface(String scheme);

    IRemoteFileSystem getRemoteFileSystemInterface(in ParcelableObject fileSystem);

    IRemotePosixFileStore getRemotePosixFileStoreInterface(in ParcelableObject fileStore);

    IRemotePosixFileAttributeView getRemotePosixFileAttributeViewInterface(
        in ParcelableObject attributeView
    );
}
