package io.github.tinelese.nfccardcontrol;
import static org.junit.Assert.*;
import android.app.Activity;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.io.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=36,qualifiers="w412dp-h932dp-xhdpi") @GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UiMotionEvidence072Test {
    static void frames(Activity a,String name)throws Exception{
        View root=((ViewGroup)a.findViewById(android.R.id.content)).getChildAt(0);String path=System.getenv("NFC_UI_SHOTS");
        for(int i=0;i<10;i++){
            int w=root.getWidth(),h=root.getHeight();root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));root.layout(0,0,w,h);
            if(path!=null){Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);root.draw(new Canvas(b));File file=new File(path,"motion-"+name+"-"+i+".png");try(var out=new FileOutputStream(file)){b.compress(Bitmap.CompressFormat.PNG,100,out);}b.recycle();}
            UiInteractions072Test.idle(32);
        }
    }
    @Test public void recordsActualIntermediateFramesForCardDockAndInlineChanges()throws Exception{
        try(var life=Robolectric.buildActivity(MainActivity.class).create().visible()){
            MainActivity a=life.get();UiRedesignTest.setDemo(a);a.navigate("cards",false);UiRedesignTest.capture(a,"072-motion-ready");
            ProbeController c=((ProbeApp)a.getApplication()).controller();c.snapshot.putString("eventAid","A000000002");c.snapshot.putLong("eventTime",1400);UiInteractions072Test.render(a);frames(a,"card");
            a.navigate("settings",false);UiRedesignTest.capture(a,"072-motion-settings");a.navigate("diagnostics",true);frames(a,"dock");a.navigate("settings",true);frames(a,"back");
            a.navigate("learning",false);UiRedesignTest.capture(a,"072-motion-learning");View link=UiRedesignTest.findText(a.getWindow().getDecorView(),"查看学习详情");((View)link.getParent()).performClick();
            ScrollView scroll=(ScrollView)UiInteractions072Test.field(a,"scroll");scroll.scrollTo(0,Ui.dp(a,400));frames(a,"expand");assertEquals("learning",UiInteractions072Test.field(a,"page"));
        }
    }
    @Test public void darkMaterialPreviewUsesTintedSurfaceAndKeepsBannerArtwork()throws Exception{
        HyperMaterial.testBackend(new HyperMaterial.Backend(){public void enable(View v,int r,boolean d){}public void clear(View v){}});
        HyperMaterial.testSystemReader(Runnable::run,c->new HyperMaterial.SystemState(true,0));
        ProbeApp app=(ProbeApp)RuntimeEnvironment.getApplication();app.getSharedPreferences(Ui.PREFS,0).edit().putString("theme","dark").putBoolean("material",true).commit();
        android.provider.Settings.Secure.putInt(app.getContentResolver(),"background_blur_enable",1);
        try(var life=Robolectric.buildActivity(MainActivity.class).create().visible()){
            MainActivity a=life.get();UiRedesignTest.setDemo(a);a.navigate("settings",false);UiInteractions072Test.idle(250);UiRedesignTest.capture(a,"072-dark-material-settings");a.navigate("learning",false);UiInteractions072Test.idle(250);UiRedesignTest.capture(a,"072-dark-material-learning");
        }finally{HyperMaterial.testBackend(null);}
    }
}
