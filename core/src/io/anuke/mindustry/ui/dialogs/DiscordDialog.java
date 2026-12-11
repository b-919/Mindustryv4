package io.anuke.mindustry.ui.dialogs;

import com.badlogic.gdx.Gdx;
import com.badlogic.gdx.graphics.Color;
import io.anuke.mindustry.graphics.Palette;
import io.anuke.ucore.scene.ui.Dialog;

import static io.anuke.mindustry.Vars.discordURL;
import static io.anuke.mindustry.Vars.ui;

public class DiscordDialog extends Dialog{

    public DiscordDialog(){
        super("", "dialog");

        float h = 70f;

        content().margin(12f);

        Color color = Color.valueOf("7289da");

        content().table(t -> {
            t.background("button").margin(0);

            t.table(img -> {
                img.image("white").height(h - 5).width(40f).color(color);
                img.row();
                img.image("white").height(5).width(40f).color(color.cpy().mul(0.8f, 0.8f, 0.8f, 1f));
            }).expandY();

            t.table(i -> {
                i.background("button");
                i.image("icon-discord").size(14 * 3);
            }).size(h).left();

            t.add("$text.discord").color(Palette.accent).growX().padLeft(10f);
        }).size(470f, h).pad(10f);

        buttons().defaults().size(170f, 50);

        buttons().button("$text.back", this::hide);
        buttons().button("$text.copylink", () -> {
            Gdx.app.getClipboard().setContents(discordURL);
        });
        buttons().button("$text.openlink", () -> {
            if(!Gdx.net.openURI(discordURL)){
                ui.showError("$text.linkfail");
                Gdx.app.getClipboard().setContents(discordURL);
            }
        });
    }
}
