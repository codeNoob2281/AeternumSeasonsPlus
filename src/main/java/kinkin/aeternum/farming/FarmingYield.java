package kinkin.aeternum.farming;

import java.util.concurrent.ThreadLocalRandom;
import java.util.random.RandomGenerator;
import kinkin.aeternum.farming.adapter.CalendarAdapter;
import org.bukkit.block.Block;

record FarmingYield(CalendarAdapter calendar, GreenhouseDetector greenhouse) {
   FarmingHarvestPolicy.Species resolve(Block block, FarmingSettings.Plant species, int stage) {
      if (stage != species.stages()) {
         return species.harvestPolicy(0);
      } else {
         boolean inSeason = (Boolean)this.calendar.snapshot(block.getWorld()).map((date) -> species.fruitSeasons().contains(date.season())).orElse(false);
         Rules rules = species.harvest();
         boolean checkRoof = !inSeason || !rules.optimal().equals(rules.greenhouse());
         int amount = rules.mature(inSeason, checkRoof && this.greenhouse.isGreenhouse(block, species), ThreadLocalRandom.current());
         return species.harvestPolicy(amount);
      }
   }

   static record Range(int min, int max) {
      int roll(RandomGenerator random) {
         return this.min == this.max ? this.min : random.nextInt(this.min, this.max + 1);
      }

      String label() {
         return this.min == this.max ? String.valueOf(this.min) : this.min + "-" + this.max;
      }
   }

   static record Rules(int early, int offSeason, Range optimal, Range greenhouse) {
      int mature(boolean inSeason, boolean sheltered, RandomGenerator random) {
         if (sheltered) {
            return this.greenhouse.roll(random);
         } else {
            return inSeason ? this.optimal.roll(random) : this.offSeason;
         }
      }
   }
}
