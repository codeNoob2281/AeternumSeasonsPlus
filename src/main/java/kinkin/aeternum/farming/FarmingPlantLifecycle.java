package kinkin.aeternum.farming;

/**
 * 植株状态提交的乐观并发校验。
 *
 * <p>收获/破坏流程在读取植株后，需要用读取时拿到的 {@code expected} 实例
 * 确认区块数据中的植株没有被其他操作替换，再应用 {@link FarmingHarvestPolicy.Result}。
 * 这里以引用相等（{@code ==}）而非值相等比较，因为状态更新总是以新的
 * {@link FarmingChunkData.Plant} 实例写回，引用变化即代表状态已被更新。</p>
 */
final class FarmingPlantLifecycle {
    private FarmingPlantLifecycle() {
    }

    /**
     * 在植株未被替换的前提下提交收获结果。
     *
     * @return 是否成功提交；预期植株已变化、或结果要求保留植株却无掉落/阶段未回退时返回 {@code false}
     */
    static boolean commit(FarmingChunkData chunk, FarmingChunkData.Position pos, FarmingChunkData.Plant expected, FarmingHarvestPolicy.Result result) {
        if (expected == null || chunk.get(pos) != expected) {
            return false;
        }

        if (result.removePlant()) {
            chunk.remove(pos);
            return true;
        }

        // 不挖除植株时，只有确实有掉落且阶段回退才写回，避免无效刷新与视觉版本增长。
        if (result.drops().isEmpty() || result.nextStage() >= expected.stage()) {
            return false;
        }

        chunk.put(pos, new FarmingChunkData.Plant(expected.species(), result.nextStage(), 0L, expected.natural()));
        return true;
    }
}
