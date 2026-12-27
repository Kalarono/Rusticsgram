package io.rustics.gram;

import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.Signature;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=23)
public class ReleasePackageTest {
    @Rule public TemporaryFolder cache=new TemporaryFolder();

    private File archive(String... names) throws IOException {
        File file=cache.newFile();
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(file))){
            for(String name:names){
                zip.putNextEntry(new ZipEntry("lib/"+name+".so"));
                zip.write(1);
                zip.closeEntry();
            }
        }
        return file;
    }

    @Test public void actualPackageAbiAndFlavorMustAgreeEvenWithTranslation() throws Exception {
        File lite=archive("armeabi-v7a/librustics","armeabi-v7a/libtdjson");
        assertEquals("armeabi-v7a",ReleasePackage.abi(lite,"lite"));
        assertThrows(IOException.class,()->ReleasePackage.abi(lite,"calls"));
        File calls=archive("x86_64/librustics","x86_64/libtdjson","x86_64/libntgcalls");
        assertEquals("x86_64",ReleasePackage.abi(calls,"calls"));
        assertThrows(IOException.class,()->ReleasePackage.abi(calls,"lite"));
        assertThrows(IOException.class,()->ReleasePackage.abi(archive("x86/librustics","arm64-v8a/libtdjson"),"lite"));
        assertThrows(IOException.class,()->ReleasePackage.abi(archive("x86/librustics","x86/libtdjson","x86/libextra"),"lite"));
        assertThrows(IOException.class,()->ReleasePackage.abi(archive("mips/librustics","mips/libtdjson"),"lite"));
    }

    private static PackageInfo info(int version,String name){
        PackageInfo info=new PackageInfo();
        info.packageName="io.rustics.gram";
        info.versionName=name;
        info.versionCode=version;
        info.applicationInfo=new ApplicationInfo();
        info.signatures=new Signature[]{new Signature("1112")};
        return info;
    }

    @Test public void requiresExactlyOneMatchingSignerAndStrictlyNewerPackage(){
        PackageInfo installed=info(10,"1.0.0"),update=info(11,"1.1.0");
        assertTrue(ReleasePackage.matches(installed,update,"1.1.0"));
        assertFalse(ReleasePackage.matches(installed,update,"1.2.0"));
        assertFalse(ReleasePackage.matches(installed,info(9,"1.1.0"),"1.1.0"));
        assertFalse(ReleasePackage.matches(installed,info(10,"1.1.0"),"1.1.0"));
        assertFalse(ReleasePackage.matches(installed,info(11,"0.9.9"),"0.9.9"));
        update.signatures=new Signature[]{new Signature("1112"),new Signature("9912")};
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        update.signatures=new Signature[]{new Signature("9912")};
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        update.signatures=null;
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
    }

    @Test public void rejectsForeignPackageOrDebugBuild(){
        PackageInfo installed=info(10,"1.0.0"),update=info(11,"1.1.0");
        update.packageName="other";
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        update.packageName=installed.packageName;
        update.applicationInfo.flags=ApplicationInfo.FLAG_DEBUGGABLE;
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        assertFalse(ReleasePackage.matches(installed,null,"1.1.0"));
        assertFalse(ReleasePackage.canInstall());
    }

    @Test @Config(sdk=34) public void modernAndroidUsesCurrentSignerAndLongCode(){
        PackageInfo installed=info(10,"1.0.0"),update=info(11,"1.1.0");
        installed.signingInfo=new android.content.pm.SigningInfo();
        update.signingInfo=new android.content.pm.SigningInfo();
        org.robolectric.shadows.ShadowSigningInfo current=org.robolectric.shadow.api.Shadow.extract(installed.signingInfo);
        org.robolectric.shadows.ShadowSigningInfo candidate=org.robolectric.shadow.api.Shadow.extract(update.signingInfo);
        current.setSignatures(installed.signatures);
        candidate.setSignatures(update.signatures);
        assertTrue(ReleasePackage.matches(installed,update,"1.1.0"));
        installed.setLongVersionCode(1L<<32);
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        update.setLongVersionCode((1L<<32)+1);
        assertTrue(ReleasePackage.matches(installed,update,"1.1.0"));
        update.applicationInfo.minSdkVersion=35;
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
        update.applicationInfo.minSdkVersion=23;
        candidate.setPastSigningCertificates(installed.signatures);
        candidate.setSignatures(new Signature[]{new Signature("ffee")});
        assertFalse(ReleasePackage.matches(installed,update,"1.1.0"));
    }

    @Test @Config(sdk=34) public void modernAndroidMustNotFallBackToLegacySigner(){
        assertFalse(ReleasePackage.matches(info(10,"1.0.0"),info(11,"1.1.0"),"1.1.0"));
    }
}
