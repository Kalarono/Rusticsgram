package io.rustics.gram;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;
import java.io.File;
import java.io.IOException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Fail closed if our single-ABI APK layout or current signing identity changes. */
final class ReleasePackage {
    static final class Unsupported extends IOException {}
    private static final String APP="io.rustics.gram";

    static boolean canInstall(){
        return "release".equals(BuildConfig.BUILD_TYPE) && APP.equals(BuildConfig.APPLICATION_ID)
                && !BuildConfig.DEBUG;
    }

    static String activeAbi(Context context) throws Unsupported {
        try{
            return abi(new File(context.getApplicationInfo().sourceDir),BuildConfig.FLAVOR);
        }catch(IOException | RuntimeException e){
            throw new Unsupported();
        }
    }

    static String abi(File apk,String flavor) throws IOException {
        Set<String> required=new HashSet<>();
        required.add("librustics.so");
        required.add("libtdjson.so");
        if("calls".equals(flavor))required.add("libntgcalls.so");
        else if(!"lite".equals(flavor))throw new Unsupported();
        String selected=null;
        try(ZipFile zip=new ZipFile(apk)){
            Enumeration<? extends ZipEntry> entries=zip.entries();
            while(entries.hasMoreElements()){
                ZipEntry entry=entries.nextElement();
                String name=entry.getName();
                if(!name.startsWith("lib/") || !name.endsWith(".so"))continue;
                String[] path=name.split("/");
                if(path.length!=3 || !required.remove(path[2]) || entry.getSize()<=0
                        || !path[1].matches("armeabi-v7a|arm64-v8a|x86|x86_64")
                        || (selected!=null && !selected.equals(path[1])))throw new Unsupported();
                selected=path[1];
            }
        }
        if(!required.isEmpty() || selected==null)throw new Unsupported();
        return selected;
    }

    private static Signature signer(PackageInfo info){
        Signature[] array;
        if(Build.VERSION.SDK_INT>=28){
            if(info.signingInfo==null)return null;
            array=info.signingInfo.getApkContentsSigners();
        }else array=info.signatures;
        return array!=null && array.length==1?array[0]:null;
    }

    private static long code(PackageInfo info){
        return Build.VERSION.SDK_INT>=28?info.getLongVersionCode():info.versionCode;
    }

    private static boolean production(PackageInfo info){
        return info!=null && APP.equals(info.packageName) && info.applicationInfo!=null
                && (info.applicationInfo.flags&(ApplicationInfo.FLAG_DEBUGGABLE|ApplicationInfo.FLAG_TEST_ONLY))==0;
    }

    static boolean matches(PackageInfo installed,PackageInfo update,String expected){
        if(!production(installed) || !production(update) || expected==null
                || !expected.equals(update.versionName) || !GithubReleases.newer(installed.versionName,expected)
                || code(update)<=code(installed))return false;
        if(Build.VERSION.SDK_INT>=24 && update.applicationInfo.minSdkVersion>Build.VERSION.SDK_INT)return false;
        Signature current=signer(installed);
        return current!=null && current.equals(signer(update));
    }

    static void verify(Context context,File file,GithubReleases.Release release) throws ReleaseClient.Invalid {
        try{
            if(!canInstall() || file.length()!=release.size)throw new ReleaseClient.Invalid();
            PackageManager pm=context.getPackageManager();
            int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
            PackageInfo installed=pm.getPackageInfo(APP,flags);
            PackageInfo update=pm.getPackageArchiveInfo(file.getPath(),flags);
            if(!matches(installed,update,release.version)
                    || !activeAbi(context).equals(abi(file,BuildConfig.FLAVOR)))throw new ReleaseClient.Invalid();
        }catch(IOException | RuntimeException | PackageManager.NameNotFoundException e){
            throw new ReleaseClient.Invalid();
        }
    }

    private ReleasePackage(){}
}
