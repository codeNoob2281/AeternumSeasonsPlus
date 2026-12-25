package kinkin.aeternum.farming;

import kinkin.aeternum.calendar.LunarPhase;
import kinkin.aeternum.calendar.Season;

final class CropGrowthPolicy {
   private final CropSettings settings;

   CropGrowthPolicy(CropSettings settings) {
      this.settings = settings;
   }

   Decision evaluate(CropRule rule, Context context, double random) {
      if (context.night() && context.moon() == LunarPhase.NEW_MOON && this.settings.moon().newMoonFreezesAtNight()) {
         return new Decision(true, 0);
      } else {
         double speed = (double)0.0F;
         switch (context.environment()) {
            case GREENHOUSE:
               speed = (double)1.0F;
               if (context.light() < rule.requiredLight()) {
                  speed *= this.settings.lowLightMultiplier();
               }

               if (context.season() == Season.WINTER) {
                  speed += this.settings.greenhouse().winterBonus();
               }
               break;
            case UNDERGROUND:
               if (context.light() < rule.undergroundLight()) {
                  return new Decision(true, 0);
               }

               speed = this.settings.undergroundSlowMultiplier();
               break;
            case OUTDOOR:
               speed = context.seasonAllowed() ? (double)1.0F : this.settings.offSeasonGrowthChance();
               if (context.light() < rule.requiredLight()) {
                  speed *= this.settings.lowLightMultiplier();
               }

               if (context.seasonAllowed() && context.raining()) {
                  speed += this.settings.rainGrowthBonus();
               }
         }

         if (context.night() && context.moon() == LunarPhase.FULL_MOON) {
            speed += this.settings.moon().fullGrowthBonus();
         }

         if (speed <= (double)0.0F) {
            return new Decision(true, 0);
         } else if (speed < (double)1.0F) {
            return new Decision(random >= speed, 0);
         } else {
            double extra = speed - (double)1.0F;
            int ages = (int)Math.floor(extra);
            if (random < extra - (double)ages) {
               ++ages;
            }

            return new Decision(false, ages);
         }
      }
   }

   boolean boneMealAllowed(CropRule rule, Context context, double random) {
      if (context.night() && context.moon() == LunarPhase.NEW_MOON && this.settings.moon().newMoonFreezesAtNight()) {
         return false;
      } else if (context.environment() == CropEnvironment.GREENHOUSE) {
         return true;
      } else if (context.environment() == CropEnvironment.UNDERGROUND) {
         return context.light() >= rule.undergroundLight();
      } else {
         return context.seasonAllowed() || random < this.settings.boneMealOffSeasonChance();
      }
   }

   static record Context(CropEnvironment environment, Season season, boolean seasonAllowed, int light, boolean raining, boolean night, LunarPhase moon, boolean pestRefuge) {
   }

   static record Decision(boolean cancel, int extraAges) {
   }
}
