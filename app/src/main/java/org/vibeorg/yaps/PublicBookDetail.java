package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

final class PublicBookDetail {
    private PublicBookDetail() {}

    static ScrollView create(MainActivity host, Catalog.Item item, JSONObject edition) {
        IosShelfUi ui=new IosShelfUi(host);
        ScrollView page=new ScrollView(host);
        page.setTag(item);
        LinearLayout body=ui.column();
        body.setPadding(ui.dp(20),ui.dp(84),ui.dp(20),host.chromeClearance()+ui.dp(28));
        page.addView(body);
        boolean audio="audiobook".equals(item.type);
        LinearLayout.LayoutParams poster=new LinearLayout.LayoutParams(ui.dp(audio?200:150),ui.dp(audio?200:224));
        poster.gravity=Gravity.CENTER_HORIZONTAL;
        poster.bottomMargin=ui.dp(20);
        android.view.View graphic=ui.artwork(item,audio?200:150,audio?200:224);
        graphic.setContentDescription(item.title);
        body.addView(graphic,poster);
        body.addView(ui.headline(item.title,28,Color.WHITE));
        if (!item.subtitle.isEmpty()) body.addView(ui.text(item.subtitle,17,IosShelfUi.SUBTITLE,false));
        JSONArray narrators=edition.optJSONArray("readers");
        if (narrators!=null && narrators.length()>0) {
            List<String> names=new ArrayList<>();
            for (int i=0;i<narrators.length();i++) names.add(narrators.optString(i));
            body.addView(ui.text("Читают · "+String.join(", ",names),16,IosShelfUi.SUBTITLE,false));
        }
        String age=edition.optString("age");
        if (!age.isEmpty()) body.addView(ui.text(age,14,IosShelfUi.SUBTITLE,false));
        for (String[] field : new String[][]{{"publisher","Издательство"},{"publicationDate","Дата публикации"},{"isbn","ISBN"},
                {"pages","Страницы"},{"language","Язык"}}) {
            String value=edition.optString(field[0]);
            if (!value.isEmpty()) body.addView(ui.text(field[1]+" · "+value,15,IosShelfUi.SUBTITLE,false));
        }
        if (!item.description.isEmpty()) {
            TextView summary=ui.text(item.description,16,Color.WHITE,false);
            summary.setPadding(0,ui.dp(16),0,ui.dp(16));
            body.addView(summary);
        }
        Catalog.Item own=host.publicBooks().ownedEdition(item);
        if (own!=null) {
            String action=audio ? "Слушать" : "Читать";
            body.addView(host.detailButton(action,audio?"iconHeadphones":"iconRead",action,48,true,() -> host.openRecent(own)));
        }
        Catalog.Item target=host.publicBooks().resource(edition.optString("target"));
        if (target!=null && !target.key().equals(item.key()))
            body.addView(host.detailButton(target.title,"iconChevronRight",target.title,48,true,() -> host.open(target)));
        List<Catalog.Item> members=host.publicBooks().placements(edition.optJSONArray("members"),!host.isPersonalMode());
        if (!members.isEmpty()) new CatalogShelves(host).media(body,"В подборке",members,3,false);
        if (!item.url.isEmpty()) body.addView(host.detailButton("Открыть в Яндекс Книгах","iconChevronRight","Открыть в Яндекс Книгах",48,true,
                () -> host.openSource(item.url)));
        return page;
    }
}
