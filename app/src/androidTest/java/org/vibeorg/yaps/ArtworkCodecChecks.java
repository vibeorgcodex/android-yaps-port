package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.os.SystemClock;
import android.graphics.Rect;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

/** Checks the Android platform decoder, the production alias resolver and the displayed title art. */
final class ArtworkCodecChecks {
    private static final class Sample {
        final String key, path, mime;
        final int width,height,minAlpha,maxAlpha;
        final boolean converted;
        Sample(String key,String path,String mime,int width,int height,int minAlpha,int maxAlpha,boolean converted) {
            this.key=key; this.path="ios_visual/"+path; this.mime=mime;
            this.width=width; this.height=height; this.minAlpha=minAlpha; this.maxAlpha=maxAlpha; this.converted=converted;
        }
    }

    static String run(Instrumentation runner, MainActivity host) throws Exception {
        Sample[] samples={
                new Sample("promoHQMovie4540126","images/promoHQMovie4540126.jpg","image/jpeg",2000,3000,255,255,false),
                new Sample("filmArt328","cinema/328.webp","image/webp",900,1336,255,255,false),
                new Sample("shelfBookNinth","images/shelfBookNinth.png","image/webp",712,1142,255,255,true),
                new Sample("promoHQMonetochkaArtist","images/promoHQMonetochkaArtist.png","image/webp",1000,1000,255,255,true),
                new Sample("artistWave8287582","waves/8287582.webp","image/webp",936,936,0,255,false),
                new Sample("promoArtistWaveColor7","images/promoArtistWaveColor7.png","image/webp",840,840,14,230,true),
                new Sample("promoLogo5283168","promo/5283168-logo.png","image/webp",328,47,0,255,true)};
        StringBuilder report=new StringBuilder();
        for (Sample sample:samples) decode(host,sample,report);
        Catalog catalog=new Catalog(host);
        List<Catalog.Item> options=catalog.local();
        if (host.usesPersonalCatalog()) {
            if(!host.getPackageName().endsWith(".u888911f11be9c480")) throw new AssertionError("Screenshot QA uses the synthetic profile only");
            for(String medium:new String[]{"film","book","artist"}) {
                Catalog.Item found=null;
                for(Catalog.Item item:options) {
                    if(("film".equals(medium)?item.isCinema():medium.equals(item.type)) && !PersonalCatalog.path(item.image).isEmpty()) {found=item;break;}
                }
                if(found==null) throw new AssertionError("Synthetic viewer needs "+medium+" cover");
                display(runner,host,found,medium,report);
            }
        } else {
            for(String[] sample:new String[][]{{"kp-4540126","film"},{"local-shelf-ninth","book"}}) {
                Catalog.Item item=options.stream().filter(v->v.id.equals(sample[0])).findFirst().orElseThrow(AssertionError::new);
                display(runner,host,item,sample[1],report);
            }
        }
        return report.toString();
    }

    private static void decode(MainActivity host, Sample sample,StringBuilder report) throws Exception {
        String physical=StockArtwork.path(host,sample.path);
        check(sample.converted!=sample.path.equals(physical),"Storage alias "+sample.key);
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        try(InputStream input=host.getAssets().open(physical)){ BitmapFactory.decodeStream(input,null,bounds); }
        check(sample.mime.equals(bounds.outMimeType) && bounds.outWidth==sample.width && bounds.outHeight==sample.height,"Bounds or MIME "+sample.key);
        BitmapFactory.Options full=new BitmapFactory.Options();
        full.inPreferredConfig=Bitmap.Config.ARGB_8888;
        try(InputStream input=host.getAssets().open(physical)){
            Bitmap image=BitmapFactory.decodeStream(input,null,full);
            check(image!=null && image.getWidth()==sample.width && image.getHeight()==sample.height,"Full Android bitmap "+sample.key);
            int low=255,high=image.hasAlpha()?0:255;
            if(image.hasAlpha()) {
                int[] row=new int[image.getWidth()];
                for(int y=0;y<image.getHeight();y++){
                    image.getPixels(row,0,row.length,0,y,row.length,1);
                    for(int color:row){ int alpha=Color.alpha(color); low=Math.min(low,alpha); high=Math.max(high,alpha); }
                }
            }
            image.recycle();
            check(low==sample.minAlpha && high==sample.maxAlpha,"Alpha "+sample.key+" actual "+low+".."+high);
            Drawable loaded=IosAssets.image(host,sample.key,128,128);
            check(loaded instanceof BitmapDrawable,"Production artwork lookup "+sample.key);
            report.append("\n").append(sample.key).append(" ").append(bounds.outMimeType).append(" ")
                  .append(bounds.outWidth).append("x").append(bounds.outHeight).append(" alpha=").append(low).append("..").append(high);
        }
    }

    private static void display(Instrumentation runner,MainActivity host,Catalog.Item item,String medium,StringBuilder report) throws Exception {
        List<int[]> expected=new ArrayList<>();
        for(String key:new String[]{IosAssets.artworkKey(item),item.cinemaBackdrop.startsWith("asset:")?item.cinemaBackdrop.substring(6):""}) {
            Drawable photo=IosAssets.image(host,key,128,128);
            if(photo instanceof BitmapDrawable)expected.add(fingerprint(((BitmapDrawable)photo).getBitmap()));
        }
        check(!expected.isEmpty(),"Reference artwork for "+medium);
        runner.runOnMainSync(()->host.open(item));
        PersonalCatalogChecks.waitUntil(()->PersonalCatalogChecks.ui(runner,()->visibleArtwork(host.findViewById(R.id.detail_cover),expected)),
                "Decoded "+medium+" art on an actual app detail");
        Bitmap screen=renderedScreen(runner,host,expected,medium);
        File path=new File(host.getExternalFilesDir(null),"qa-codec-"+medium+".png");
        try(FileOutputStream stream=new FileOutputStream(path)) { check(screen.compress(Bitmap.CompressFormat.PNG,100,stream),"Screenshot encoding"); }
        finally { screen.recycle(); }
        report.append("\nQA_SCREEN_codec-").append(medium).append("=").append(path.getAbsolutePath());
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
    }

    private static int[] fingerprint(Bitmap bitmap) {
        int[] rgb=new int[49];
        for(int y=0;y<7;y++)for(int x=0;x<7;x++)rgb[y*7+x]=bitmap.getPixel((2*x+1)*bitmap.getWidth()/14,(2*y+1)*bitmap.getHeight()/14);
        return rgb;
    }

    private static boolean visibleArtwork(View root,List<int[]> samples) {
        return matchingArtwork(root,samples)!=null;
    }

    private static ImageView matchingArtwork(View v,List<int[]> samples) {
        if(v instanceof ImageView && v.getWidth()>=48 && v.getHeight()>=48 && v.getGlobalVisibleRect(new Rect())) {
            Drawable drawable=((ImageView)v).getDrawable();
            if(drawable instanceof BitmapDrawable){
                Bitmap bitmap=((BitmapDrawable)drawable).getBitmap();
                if(bitmap!=null && !bitmap.isRecycled() && bitmap.getConfig()!=Bitmap.Config.HARDWARE) {
                    int[] actual=fingerprint(bitmap);
                    for(int[] expected:samples){
                        long total=0;
                        for(int i=0;i<actual.length;i++) total+=Math.abs(Color.red(actual[i])-Color.red(expected[i]))+
                                Math.abs(Color.green(actual[i])-Color.green(expected[i]))+Math.abs(Color.blue(actual[i])-Color.blue(expected[i]));
                        if(total<actual.length*3*14) return (ImageView) v;
                    }
                }
            }
        }
        if(v instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)v;
            for(int i=0;i<group.getChildCount();i++) {
                ImageView found=matchingArtwork(group.getChildAt(i),samples);
                if(found!=null) return found;
            }
        }
        return null;
    }

    // ImageView.setImageDrawable can complete one or more frames before SurfaceFlinger presents it.
    // Compare the pixels of the displayed surface with the drawable at matching image coordinates.
    private static Bitmap renderedScreen(Instrumentation runner,MainActivity host,List<int[]> expected,String medium) {
        long deadline=SystemClock.elapsedRealtime()+18000;
        int best=0;
        while(SystemClock.elapsedRealtime()<deadline) {
            int[][] points=PersonalCatalogChecks.ui(runner,()->{
                ImageView image=matchingArtwork(host.findViewById(R.id.detail_cover),expected);
                if(image==null) return new int[0][];
                image.invalidate();
                return screenSamples(image);
            });
            SystemClock.sleep(250);
            Bitmap screenshot=runner.getUiAutomation().takeScreenshot();
            if(screenshot==null) continue;
            int matched=0;
            for(int[] p:points) {
                if(p[0]<0 || p[1]<0 || p[0]>=screenshot.getWidth() || p[1]>=screenshot.getHeight()) continue;
                int actual=screenshot.getPixel(p[0],p[1]);
                int distance=Math.abs(Color.red(actual)-Color.red(p[2]))+
                        Math.abs(Color.green(actual)-Color.green(p[2]))+Math.abs(Color.blue(actual)-Color.blue(p[2]));
                if(distance<=105) matched++;
            }
            best=Math.max(best,matched);
            if(points.length>=20 && matched*2>=points.length) return screenshot;
            screenshot.recycle();
        }
        throw new AssertionError("The displayed "+medium+" artwork did not match its decoded cover; best matching points="+best);
    }

    private static int[][] screenSamples(ImageView image) {
        BitmapDrawable drawable=(BitmapDrawable)image.getDrawable();
        Bitmap bitmap=drawable.getBitmap();
        Rect bounds=drawable.getBounds();
        Matrix inverse=new Matrix();
        if(bounds.isEmpty() || !image.getImageMatrix().invert(inverse)) return new int[0][];
        int[] origin=new int[2];
        image.getLocationOnScreen(origin);
        List<int[]> points=new ArrayList<>();
        for(int row=0;row<7;row++) for(int column=0;column<7;column++) {
            // Avoid the top toolbar, cover edge/spine and the lower scrim on cinema detail screens.
            int x=Math.round(image.getWidth()*(.18f+column*.10f));
            int y=Math.round(image.getHeight()*(.17f+row*.065f));
            float[] pixel={x-image.getPaddingLeft(),y-image.getPaddingTop()};
            inverse.mapPoints(pixel);
            int bx=(int)((pixel[0]-bounds.left)*bitmap.getWidth()/bounds.width());
            int by=(int)((pixel[1]-bounds.top)*bitmap.getHeight()/bounds.height());
            if(bx>=0 && bx<bitmap.getWidth() && by>=0 && by<bitmap.getHeight())
                points.add(new int[]{origin[0]+x,origin[1]+y,bitmap.getPixel(bx,by)});
        }
        return points.toArray(new int[0][]);
    }

    private static void check(boolean ok,String message){ if(!ok) throw new AssertionError(message); }
    private ArtworkCodecChecks() {}
}
