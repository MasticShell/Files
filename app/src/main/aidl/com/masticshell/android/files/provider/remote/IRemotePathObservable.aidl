package com.masticshell.android.files.provider.remote;

import com.masticshell.android.files.provider.remote.ParcelableException;
import com.masticshell.android.files.util.RemoteCallback;

interface IRemotePathObservable {
    void addObserver(in RemoteCallback observer);

    void close(out ParcelableException exception);
}
