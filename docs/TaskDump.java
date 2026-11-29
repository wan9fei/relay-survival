import com.jhjack.relay.task.RelayTasks;
import com.jhjack.relay.task.TaskDefinition;

/**
 * 离线核对"任务按回合时长缩放"后的显示名 / 时限 / 奖惩。
 * 用法：javac -cp <runtime-cp> -d docs/dump docs/TaskDump.java
 *      java -cp "docs/dump;<runtime-cp>" TaskDump [回合秒数]
 */
public class TaskDump {

    public static void main(String[] args) {
        int turn = args.length > 0 ? Integer.parseInt(args[0]) : 60;
        System.out.println("total=" + RelayTasks.count() + "  回合时长=" + turn + "s（基准 600s，系数 "
                + String.format("%.2f", turn / 600.0) + "）");
        System.out.println();
        int shown = 0;
        int skipped = 0;
        for (TaskDefinition base : RelayTasks.all()) {
            TaskDefinition d = base.scaledFor(turn, 600);
            if (d == null) {
                skipped++;
                System.out.printf("#%-3d 不出现（缩放后数量 <= 0.5）  原名: %s%n", base.id(), base.name());
                continue;
            }
            shown++;
            System.out.printf("#%-3d %-6s %-14s %-30s 时限=%-6s OK=%s BAD=%s%n",
                    d.id(), d.kind().name(), d.dimension().name(), d.displayName(),
                    d.hasTimer() ? (d.durationSeconds() / 60) + "m" + (d.durationSeconds() % 60) + "s" : "结算",
                    d.reward().describe(), d.penalty().describe());
        }
        System.out.println();
        System.out.println("出现 " + shown + " 条 / 因缩放被排除 " + skipped + " 条");
    }
}
