package kinkin.aeternum.farming;

import java.util.Set;
import kinkin.aeternum.calendar.Season;

final class FarmingGrowthClock {
   private FarmingGrowthClock() {
   }

   static State advance(FarmingChunkData.Plant plant, FarmingSettings.Plant species, int interval, Season season, boolean greenhouse, boolean conditions) {
      return advance(plant, species, interval, season, greenhouse, conditions, (double)1.0F);
   }

   static State advance(FarmingChunkData.Plant plant, FarmingSettings.Plant species, int interval, Season season, boolean greenhouse, boolean conditions, double multiplier) {
      long ticks = species.growthTicks();
      State current = new State(plant.stage(), Math.min(ticks - 1L, plant.progressTicks()));
      State next = advance(current, species.stages(), ticks, Math.round((double)species.observedTicks(interval, season, greenhouse) * multiplier), season, species.seasons(), greenhouse, conditions, true);

      for(int stage = current.stage() + 1; stage <= next.stage(); ++stage) {
         if (!species.allowsStage(stage, season, greenhouse)) {
            return new State(stage - 1, ticks - 1L);
         }
      }

      return next;
   }

   static State advance(State current, int finalStage, long ticksPerStage, long observedTicks, Season season, Set allowedSeasons, boolean greenhouse, boolean conditionsValid, boolean continuouslyObserved) {
      if (finalStage >= 0 && ticksPerStage > 0L && observedTicks >= 0L && current.stage() >= 0 && current.stage() <= finalStage && current.progressTicks() >= 0L && current.progressTicks() < ticksPerStage) {
         if (continuouslyObserved && conditionsValid && (greenhouse || allowedSeasons.contains(season)) && current.stage() != finalStage) {
            long remainingStages = (long)(finalStage - current.stage());
            long needed = remainingStages > Long.MAX_VALUE / ticksPerStage ? Long.MAX_VALUE : remainingStages * ticksPerStage;
            long progress = observedTicks > Long.MAX_VALUE - current.progressTicks() ? Long.MAX_VALUE : current.progressTicks() + observedTicks;
            return progress >= needed ? new State(finalStage, 0L) : new State(current.stage() + (int)(progress / ticksPerStage), progress % ticksPerStage);
         } else {
            return current;
         }
      } else {
         throw new IllegalArgumentException();
      }
   }

   static record State(int stage, long progressTicks) {
   }
}
