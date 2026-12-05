package com.masticshell.android.files.provider.remote;

import com.masticshell.android.files.provider.remote.ParcelableException;

interface IRemoteFileSystem {
    void close(out ParcelableException exception);
}
