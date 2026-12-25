package kinkin.aeternum.farming;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import kinkin.aeternum.calendar.Season;
import org.bukkit.Material;

public record CropRule(Material crop, Material seed, Set<Season> allowedSeasons, int requiredLight, int undergroundLight) {
   public CropRule(Material crop, Material seed, Set<Season> allowedSeasons, int requiredLight, int undergroundLight) {
      allowedSeasons = Collections.unmodifiableSet(EnumSet.copyOf(allowedSeasons));
      this.crop = crop;
      this.seed = seed;
      this.allowedSeasons = allowedSeasons;
      this.requiredLight = requiredLight;
      this.undergroundLight = undergroundLight;
   }
}
