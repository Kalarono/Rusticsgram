package io.rustics.gram;

import android.content.Context;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** The cache is private to the application. No release filename is used as a path. */
final class ReleaseDownload implements AutoCloseable {
    private static final Set<File> active=new HashSet<>();
    private static final long RESERVE=16L*1024*1024;
    static final class NoSpace extends IOException {}
    final File apk;
    final GithubReleases.Release release;
    private final String checksum;

    private ReleaseDownload(File file,GithubReleases.Release release,String checksum){
        this.apk=file;
        this.release=release;
        this.checksum=checksum;
    }

    static void checkSpace(long available,long bytes) throws NoSpace {
        if(available<2*bytes+RESERVE)throw new NoSpace();
    }

    private static synchronized File reserve(Context app,long size) throws IOException {
        File dir=new File(app.getCacheDir(),"release-update");
        if(!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory())throw new NoSpace();
        File[] leftovers=dir.listFiles();
        if(leftovers!=null)for(File file:leftovers){
            if(!active.contains(file) && file.getName().matches(
                    "[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}\\.apk"))file.delete();
        }
        checkSpace(dir.getUsableSpace(),size);
        File file=new File(dir,UUID.randomUUID()+".apk");
        if(!file.createNewFile())throw new IOException();
        active.add(file);
        return file;
    }

    private static synchronized void discard(File file){
        if(active.remove(file))file.delete();
    }

    static ReleaseDownload fetch(Context app,GithubReleases.Release release,ReleaseClient client,
                                 ReleaseClient.Progress progress) throws IOException {
        File file=reserve(app,release.size);
        boolean done=false;
        try{
            String digest;
            try(FileOutputStream output=new FileOutputStream(file)){
                digest=client.transfer(release,output,progress);
                output.getFD().sync();
            }
            ReleaseClient.check(Long.MAX_VALUE);
            if(file.length()!=release.size)throw new ReleaseClient.Interrupted();
            done=true;
            return new ReleaseDownload(file,release,digest);
        }catch(IOException e){
            if(file.getParentFile().getUsableSpace()<RESERVE+release.size)throw new NoSpace();
            throw e;
        }finally{
            if(!done)discard(file);
        }
    }

    void verify(Context app) throws IOException {
        ReleaseClient.check(Long.MAX_VALUE);
        ReleasePackage.verify(app,apk,release);
        ReleaseClient.check(Long.MAX_VALUE);
    }

    // Hash the exact bytes staged for PackageInstaller. A missing or replaced cache file
    // must not be committed even if the earlier archive and signature checks succeeded.
    void copyTo(OutputStream output) throws IOException {
        if(apk.length()!=release.size)throw new ReleaseClient.Invalid();
        MessageDigest sha=ReleaseClient.sha256();
        long length=0;
        try(FileInputStream input=new FileInputStream(apk)){
            byte[] buffer=new byte[32768];
            int n;
            while((n=input.read(buffer))!=-1){
                ReleaseClient.check(Long.MAX_VALUE);
                length+=n;
                if(length>release.size)throw new ReleaseClient.Invalid();
                sha.update(buffer,0,n);
                output.write(buffer,0,n);
            }
        }
        if(length!=release.size || !checksum.equals(ReleaseClient.hex(sha.digest())))throw new ReleaseClient.Invalid();
    }

    @Override public void close(){discard(apk);}
}
