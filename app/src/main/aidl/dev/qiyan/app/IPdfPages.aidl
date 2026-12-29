package dev.qiyan.app;
import android.os.ParcelFileDescriptor;
import android.graphics.Bitmap;
interface IPdfPages {
    int openDocument(in ParcelFileDescriptor file);
    Bitmap page(int index);
}
