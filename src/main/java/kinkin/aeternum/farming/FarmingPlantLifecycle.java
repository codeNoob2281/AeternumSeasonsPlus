package kinkin.aeternum.farming;

final class FarmingPlantLifecycle {
   private FarmingPlantLifecycle() {
   }

   static boolean commit(FarmingChunkData chunk, FarmingChunkData.Position pos, FarmingChunkData.Plant expected, FarmingHarvestPolicy.Result result) {
      if (expected != null && chunk.get(pos) == expected) {
         if (result.removePlant()) {
            chunk.remove(pos);
         } else {
            if (result.drops().isEmpty() || result.nextStage() >= expected.stage()) {
               return false;
            }

            chunk.put(pos, new FarmingChunkData.Plant(expected.species(), result.nextStage(), 0L, expected.natural()));
         }

         return true;
      } else {
         return false;
      }
   }
}
