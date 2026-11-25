/* SPDX-License-Identifier: AGPL-3.0-or-later */
package app.infinity.mpvz.validation;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.os.Bundle;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.util.Arrays;

/** Standalone fixture process uses only framework/Java classes; target libraries are not on its classpath. */
public class ImageFixtureProvider extends ContentProvider {
  @Override public boolean onCreate() { return true; }
  @Override public Bundle call(String method,String arg,Bundle extras) {
    if (!method.equals("grant")) throw new IllegalArgumentException();
    for (String name : new String[]{"sample.jpg","sample.png","sample.webp","long.png","broken.png","export.png"}) {
      int flags = Intent.FLAG_GRANT_READ_URI_PERMISSION;
      if (name.equals("export.png")) flags |= Intent.FLAG_GRANT_WRITE_URI_PERMISSION;
      getContext().grantUriPermission("app.infinity.mpvz.debug",Uri.parse("content://app.infinity.mpvz.debug.test.image-fixtures/"+name),flags);
    }
    Bundle result = new Bundle();result.putBoolean("granted",true);return result;
  }
  private synchronized File fixture(Uri uri) {
    String name = uri.getLastPathSegment();
    if (!Arrays.asList("sample.jpg", "sample.png", "sample.webp", "long.png", "broken.png", "export.png").contains(name)) throw new IllegalArgumentException();
    File file = new File(getContext().getCacheDir(), name);
    if (!file.exists()) {
      try {
        if (name.equals("export.png")) file.createNewFile();
        else if (name.equals("broken.png")) {
          try (FileOutputStream output = new FileOutputStream(file)) { output.write(new byte[]{1,2,3,4}); }
        } else {
          Bitmap bitmap = Bitmap.createBitmap(name.equals("long.png") ? 600 : 400, name.equals("long.png") ? 12000 : 300, Bitmap.Config.ARGB_8888);
          bitmap.eraseColor(Color.rgb(36,110,180));
          Canvas canvas = new Canvas(bitmap);
          Paint paint = new Paint(); paint.setColor(Color.WHITE); paint.setTextSize(42f);
          for (int y = 100; y < bitmap.getHeight(); y += 300) canvas.drawText("Image fixture " + y,20f,y,paint);
          Bitmap.CompressFormat format = name.endsWith("jpg") ? Bitmap.CompressFormat.JPEG : name.endsWith("webp") ? Bitmap.CompressFormat.WEBP_LOSSLESS : Bitmap.CompressFormat.PNG;
          try (FileOutputStream output = new FileOutputStream(file)) { bitmap.compress(format,100,output); }
          bitmap.recycle();
        }
      } catch (IOException error) { throw new IllegalStateException(error); }
    }
    return file;
  }
  @Override public ParcelFileDescriptor openFile(Uri uri,String mode) throws FileNotFoundException {
    if (uri.getLastPathSegment().equals("export.png") && mode.startsWith("w")) return ParcelFileDescriptor.open(fixture(uri),ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE);
    if (!mode.equals("r")) throw new IllegalArgumentException();
    return ParcelFileDescriptor.open(fixture(uri),ParcelFileDescriptor.MODE_READ_ONLY);
  }
  @Override public String getType(Uri uri) { String n = uri.getLastPathSegment(); return n.endsWith("jpg") ? "image/jpeg" : n.endsWith("webp") ? "image/webp" : "image/png"; }
  @Override public Cursor query(Uri uri,String[] projection,String selection,String[] args,String sort) {
    File file = fixture(uri);
    String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE} : projection;
    MatrixCursor result = new MatrixCursor(columns);
    Object[] values = new Object[columns.length];
    for (int i=0;i<columns.length;i++) values[i] = columns[i].equals(OpenableColumns.DISPLAY_NAME) ? file.getName() : columns[i].equals(OpenableColumns.SIZE) ? file.length() : null;
    result.addRow(values); return result;
  }
  @Override public Uri insert(Uri uri,ContentValues values) { throw new UnsupportedOperationException(); }
  @Override public int update(Uri uri,ContentValues values,String selection,String[] args) { throw new UnsupportedOperationException(); }
  @Override public int delete(Uri uri,String selection,String[] args) { throw new UnsupportedOperationException(); }
}
