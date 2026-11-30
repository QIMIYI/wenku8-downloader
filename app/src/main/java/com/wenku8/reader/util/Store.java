package com.wenku8.reader.util;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.IOException;
import java.io.OutputStream;

/**
 * SAF（存储访问框架）目录读写封装：用户选择的目录会被持久授权，
 * 之后可以直接在其中建子目录、写文件。
 */
public final class Store {

    private Store() {
    }

    public static Uri rootDocUri(Uri treeUri) {
        String docId = DocumentsContract.getTreeDocumentId(treeUri);
        return DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
    }

    /** 在 treeUri 根目录下创建（或复用）一个子目录 */
    public static Uri ensureDir(Context ctx, Uri treeUri, String name) throws IOException {
        Uri root = rootDocUri(treeUri);
        Uri existing = find(ctx, treeUri, root, name, DocumentsContract.Document.MIME_TYPE_DIR);
        if (existing != null) return existing;
        try {
            Uri dir = DocumentsContract.createDocument(ctx.getContentResolver(), root,
                    DocumentsContract.Document.MIME_TYPE_DIR, name);
            if (dir == null) throw new IOException("无法创建目录：" + name);
            return dir;
        } catch (Exception e) {
            throw new IOException("无法创建目录：" + e.getMessage());
        }
    }

    /** 在 parent 下创建文件；若已存在同名文件则先删除后重建 */
    public static Uri createFile(Context ctx, Uri treeUri, Uri parent, String mime, String name)
            throws IOException {
        Uri old = find(ctx, treeUri, parent, name, null);
        if (old != null) {
            try {
                DocumentsContract.deleteDocument(ctx.getContentResolver(), old);
            } catch (Exception ignored) {
            }
        }
        try {
            Uri uri = DocumentsContract.createDocument(ctx.getContentResolver(), parent, mime, name);
            if (uri == null) throw new IOException("创建文件失败：" + name);
            return uri;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("创建文件失败：" + e.getMessage());
        }
    }

    public static OutputStream openWrite(Context ctx, Uri uri) throws IOException {
        OutputStream os = ctx.getContentResolver().openOutputStream(uri, "w");
        if (os == null) throw new IOException("无法写入文件");
        return os;
    }

    private static Uri find(Context ctx, Uri treeUri, Uri parent, String name, String mime) {
        ContentResolver cr = ctx.getContentResolver();
        Cursor c = null;
        try {
            Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri,
                    DocumentsContract.getDocumentId(parent));
            c = cr.query(children, new String[]{
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE
            }, null, null, null);
            if (c != null) {
                while (c.moveToNext()) {
                    String dn = c.getString(1);
                    String mt = c.getString(2);
                    if (name.equals(dn) && (mime == null || mime.equals(mt))) {
                        return DocumentsContract.buildDocumentUriUsingTree(treeUri, c.getString(0));
                    }
                }
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        return null;
    }

    /** 读取用户所选目录的可展示名称 */
    public static String dirDisplayName(Context ctx, Uri treeUri) {
        try {
            Cursor c = ctx.getContentResolver().query(rootDocUri(treeUri),
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c != null) {
                if (c.moveToFirst()) {
                    String s = c.getString(0);
                    c.close();
                    return s;
                }
                c.close();
            }
        } catch (Exception ignored) {
        }
        return "已选目录";
    }
}
