package kinkin.aeternum.farming;

import java.util.LinkedHashMap;
import java.util.Map;

final class FarmingHarvestPolicy {
   private FarmingHarvestPolicy() {
   }

   private static int amount(Species species, int stage) {
      if (stage == species.matureStage()) {
         return species.matureProduce();
      } else {
         return stage == species.matureStage() - 1 ? species.earlyProduce() : 0;
      }
   }

   static Result breakPlant(Species species, int stage) {
      checkStage(species, stage);
      LinkedHashMap<String, Integer> drops = new LinkedHashMap();
      drops.merge(species.seed(), species.seedsOnBreak(), Integer::sum);
      int produce = amount(species, stage);
      if (produce > 0) {
         drops.merge(species.produce(), produce, Integer::sum);
      }

      return new Result(Map.copyOf(drops), true, 0);
   }

   static Result harvest(Species species, int stage) {
      checkStage(species, stage);
      int produce = amount(species, stage);
      if (produce == 0) {
         return new Result(Map.of(), false, stage);
      } else {
         return !species.reusable() ? breakPlant(species, stage) : new Result(Map.of(species.produce(), produce), false, species.regrowthStage());
      }
   }

   static void checkStage(Species species, int stage) {
      if (stage < 0 || stage > species.matureStage()) {
         throw new IllegalArgumentException();
      }
   }

   static record Species(String seed, String produce, int matureStage, int seedsOnBreak, int matureProduce, boolean reusable, int regrowthStage, int earlyProduce) {
      Species(String seed, String produce, int matureStage, int seedsOnBreak, int matureProduce, boolean reusable, int regrowthStage, int earlyProduce) {
         if (seed != null && !seed.isBlank() && produce != null && !produce.isBlank() && earlyProduce >= 0 && matureStage >= 1 && seedsOnBreak >= 1 && matureProduce >= 0 && regrowthStage >= 0 && regrowthStage < matureStage) {
            this.seed = seed;
            this.produce = produce;
            this.matureStage = matureStage;
            this.seedsOnBreak = seedsOnBreak;
            this.matureProduce = matureProduce;
            this.reusable = reusable;
            this.regrowthStage = regrowthStage;
            this.earlyProduce = earlyProduce;
         } else {
            throw new IllegalArgumentException();
         }
      }
   }

   static record Result(Map<String, Integer> drops, boolean removePlant, int nextStage) {
   }
}
