package edu.pbl.gitviz.service;

import edu.pbl.gitviz.model.ActiveTab;
import edu.pbl.gitviz.model.RepositoryRecord;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecentReposTest {

    private static final int MAX = 10;

    @Test
    void pinnedRecordsComeFirstThenTheMostRecentlyOpened() {
        RepositoryRecord newest = record("新仓库", false, "2026-11-30T09:00:00+08:00");
        RepositoryRecord middle = record("中间仓库", false, "2026-11-20T09:00:00+08:00");
        RepositoryRecord pinnedOld = record("置顶的旧仓库", true, "2026-10-01T09:00:00+08:00");

        RecentRepos.Listing listing = RecentRepos.visible(List.of(newest, middle, pinnedOld), MAX, "");

        assertEquals(List.of(pinnedOld, newest, middle), listing.visible());
        assertEquals(2, listing.nonPinnedShown(), "置顶的不计入上限");
    }

    @Test
    void onlyTheFirstMaxRecentUnpinnedRecordsAreShown() {
        List<RepositoryRecord> records = new ArrayList<>();
        records.add(record("置顶一", true, "2026-10-01T09:00:00+08:00"));
        records.add(record("置顶二", true, "2026-10-02T09:00:00+08:00"));
        for (int i = 0; i < 15; i++) {
            records.add(record("仓库" + i, false, "2026-11-" + String.format("%02d", i + 1) + "T09:00:00+08:00"));
        }

        RecentRepos.Listing listing = RecentRepos.visible(records, MAX, "");

        assertEquals(MAX + 2, listing.visible().size());
        assertEquals(MAX, listing.nonPinnedShown());
        assertEquals(15, listing.nonPinnedTotal());
    }

    @Test
    void filterMatchesDisplayNameOrPathIgnoringCase() {
        RepositoryRecord byName = record("图书管理系统", false, "2026-11-30T09:00:00+08:00");
        RepositoryRecord byPath = record("另一个项目", false, "2026-11-29T09:00:00+08:00");
        RepositoryRecord other = record("无关项目", false, "2026-11-28T09:00:00+08:00");

        RecentRepos.Listing byChineseName = RecentRepos.visible(List.of(byName, byPath, other), MAX, "图书");
        assertEquals(List.of(byName), byChineseName.visible());

        RecentRepos.Listing byPathText = RecentRepos.visible(List.of(byName, byPath, other), MAX, "另一个");
        assertEquals(List.of(byPath), byPathText.visible());

        RecentRepos.Listing everything = RecentRepos.visible(List.of(byName, byPath, other), MAX, "  ");
        assertEquals(3, everything.visible().size(), "空过滤词表示不过滤");
    }

    @Test
    void archivedRecordsAreHiddenButStillExistInTheStore() {
        RepositoryRecord archived = record("已归档", false, "2026-11-30T09:00:00+08:00").withArchived(true);
        RepositoryRecord normal = record("正常", false, "2026-11-29T09:00:00+08:00");

        RecentRepos.Listing listing = RecentRepos.visible(List.of(archived, normal), MAX, "");

        assertEquals(List.of(normal), listing.visible());
        assertFalse(listing.visible().contains(archived));
        assertTrue(listing.nonPinnedShown() >= 1);
    }

    @Test
    void excessReturnsTheOldestUnpinnedRecordsBeyondTheLimit() {
        List<RepositoryRecord> records = new ArrayList<>();
        records.add(record("置顶", true, "2026-10-01T09:00:00+08:00"));
        for (int i = 0; i < 10; i++) {
            records.add(record("仓库" + i, false, "2026-11-" + String.format("%02d", i + 1) + "T09:00:00+08:00"));
        }

        List<RepositoryRecord> excess = RecentRepos.excess(records, 3);

        assertEquals(7, excess.size(), "10 条未置顶、上限 3：最久没打开的 7 条要归档");
        assertEquals("仓库6", excess.get(0).displayName(), "最近的在前，因此超出的第一条是第 4 近的");
        assertEquals("仓库0", excess.get(6).displayName(), "最久没打开的排在最后");
        assertTrue(excess.stream().noneMatch(RepositoryRecord::pinned), "置顶的不计入上限，也不会被归档");
        assertTrue(RecentRepos.excess(records, 10).isEmpty(), "刚好等于上限时什么都不归档");
        assertTrue(RecentRepos.excess(records, 30).isEmpty());
    }

    @Test
    void excessIgnoresAlreadyArchivedRecords() {
        RepositoryRecord alreadyArchived = record("早就归档", false, "2026-11-01T09:00:00+08:00")
                .withArchived(true);
        RepositoryRecord newer = record("新的", false, "2026-11-30T09:00:00+08:00");
        RepositoryRecord older = record("旧的", false, "2026-11-02T09:00:00+08:00");

        assertEquals(List.of(older), RecentRepos.excess(List.of(alreadyArchived, newer, older), 1));
    }

    private static RepositoryRecord record(String name, boolean pinned, String lastOpenedAt) {
        // 绝对路径：记录会校验 path 是绝对路径，合成样本不能用 "C:\..." 这类只在 Windows 成立的写法
        Path path = Path.of("").toAbsolutePath().resolve("pbl").resolve(name);
        return new RepositoryRecord(UUID.randomUUID().toString(), path.toString(), name, "a".repeat(40),
                OffsetDateTime.parse("2026-10-01T09:00:00+08:00"), OffsetDateTime.parse(lastOpenedAt),
                1, 10, pinned, false, ActiveTab.HISTORY, null);
    }
}
