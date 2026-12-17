package com.neo.browser.engine

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor

class GeckoClipboardProxyProvider : ContentProvider() {

    private var delegate: ContentProvider? = null

    override fun attachInfo(context: Context?, info: ProviderInfo?) {
        super.attachInfo(context, info)
        if (context != null && GeckoPluginLoader.isGeckoInjected) {
            try {
                val clazz = Class.forName("org.mozilla.gecko.GeckoClipboardContentProvider")
                val instance = clazz.getDeclaredConstructor().newInstance() as ContentProvider
                instance.attachInfo(context, info)
                delegate = instance
            } catch (_: Throwable) {
            }
        }
    }

    override fun onCreate(): Boolean = delegate?.onCreate() ?: true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = delegate?.query(uri, projection, selection, selectionArgs, sortOrder)

    override fun getType(uri: Uri): String? = delegate?.getType(uri)

    override fun insert(uri: Uri, values: ContentValues?): Uri? = delegate?.insert(uri, values)

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        delegate?.delete(uri, selection, selectionArgs) ?: 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = delegate?.update(uri, values, selection, selectionArgs) ?: 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? =
        delegate?.openFile(uri, mode)
}
