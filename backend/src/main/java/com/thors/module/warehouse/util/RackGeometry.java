package com.thors.module.warehouse.util;

import static com.thors.module.warehouse.repository.WarehouseStore.invalid;
import static com.thors.module.warehouse.repository.WarehouseStore.num;

import java.util.*;

/**
 * Tính hình học của kệ trên sơ đồ kho: mỗi kệ là một hình chữ nhật rộng WIDTH, cao theo số tầng,
 * nằm trong vùng tọa độ 0..MAX. Hai kệ phải cách nhau ít nhất GAP.
 * Dùng để chặn kệ chồng lên nhau và tự dời các kệ đang chồng về chỗ trống gần nhất.
 */
public final class RackGeometry {
    public static final double WIDTH = 190;
    public static final double GAP = 24;
    public static final double MAX = 1800;

    private static final double EPSILON = 0.005;

    /** Lớp chỉ có hàm tĩnh, không tạo đối tượng. */
    private RackGeometry() {}

    /** Khung của một kệ trên sơ đồ: id kệ, góc trên-trái (x, y), chiều cao. */
    public record Box(
            int id,
            double x,
            double y,
            double height) {}

    /**
     * Chiều cao kệ trên sơ đồ theo số tầng (phần đầu + mỗi tầng một ô + phần chân).
     *
     * @param count số tầng
     * @return chiều cao (px)
     */
    public static double height(long count) {
        return 2 + 72 + 12 + Math.max(0, count * 44 - 4) + 48;
    }

    /** Đọc một tọa độ: không phải số / không hợp lệ thì lấy 40; làm tròn 2 chữ số và kẹp trong 0..MAX. */
    private static double coordinate(Object value) {
        double v = value instanceof Number n
                ? n.doubleValue()
                : 40;

        return Math.max(
                0,
                Math.min(MAX, Double.isFinite(v) ? round(v) : 40));
    }

    /** Làm tròn 2 chữ số thập phân. */
    private static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }

    /**
     * Tạo khung của một kệ từ tọa độ đã lưu và số tầng của kệ.
     *
     * @param rack  dòng kệ (rack_id, coordinate_x, coordinate_y)
     * @param tiers các tầng của mọi kệ
     * @return khung kệ
     */
    public static Box box(
            Map<String, Object> rack,
            List<Map<String, Object>> tiers) {
        int id = num(rack, "rack_id");

        return new Box(
                id,
                coordinate(rack.get("coordinate_x")),
                coordinate(rack.get("coordinate_y")),
                height(
                        tiers.stream()
                                .filter(t -> num(t, "rack_id") == id)
                                .count()));
    }

    /**
     * Hai khung có chồng lên nhau không (tính cả khoảng cách GAP giữa hai kệ).
     *
     * @return true nếu chồng
     */
    public static boolean overlap(Box a, Box b) {
        return a.x() < b.x() + WIDTH + GAP - EPSILON
                && a.x() + WIDTH + GAP > b.x() + EPSILON
                && a.y() < b.y() + b.height() + GAP - EPSILON
                && a.y() + a.height() + GAP > b.y() + EPSILON;
    }

    /**
     * Tìm kệ đầu tiên (khác chính nó) mà khung đang xét bị chồng lên.
     *
     * @param candidate khung đang xét
     * @param occupied  khung các kệ khác
     * @return kệ bị chồng, hoặc rỗng nếu không chồng
     */
    public static Optional<Box> collision(
            Box candidate,
            List<Box> occupied) {
        return occupied.stream()
                .filter(b ->
                        b.id() != candidate.id()
                                && overlap(candidate, b))
                .findFirst();
    }

    /**
     * Tìm chỗ trống gần chỗ mong muốn nhất: thử các tọa độ sát cạnh các kệ đang có,
     * ưu tiên cùng hàng, rồi gần nhất, rồi trên-trái.
     *
     * @param preferred khung ở chỗ mong muốn
     * @param occupied  khung các kệ đã đặt
     * @return khung ở chỗ trống
     * @throws ApiException 400 nếu sơ đồ không còn chỗ
     */
    private static Box free(
            Box preferred,
            List<Box> occupied) {
        if (collision(preferred, occupied).isEmpty()) {
            return preferred;
        }

        var xs = new LinkedHashSet<Double>(
                List.of(preferred.x(), 0.0, 40.0));
        var ys = new LinkedHashSet<Double>(
                List.of(preferred.y(), 0.0, 40.0));

        for (var r : occupied) {
            xs.add(round(r.x() + WIDTH + GAP));
            xs.add(round(r.x() - WIDTH - GAP));
            ys.add(round(r.y() + r.height() + GAP));
            ys.add(round(r.y() - preferred.height() - GAP));
        }

        Box best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        double bestRowDistance = Double.POSITIVE_INFINITY;

        for (double x : xs) {
            for (double y : ys) {
                if (x < 0 || y < 0 || x > MAX || y > MAX) {
                    continue;
                }

                var candidate = new Box(
                        preferred.id(),
                        x,
                        y,
                        preferred.height());

                if (collision(candidate, occupied).isPresent()) {
                    continue;
                }

                double distance =
                        Math.pow(x - preferred.x(), 2)
                                + Math.pow(y - preferred.y(), 2);

                double rowDistance = Math.abs(y - preferred.y());

                if (best == null
                        || rowDistance < bestRowDistance - EPSILON
                        || (
                        Math.abs(rowDistance - bestRowDistance) <= EPSILON
                                && (
                                distance < bestDistance - EPSILON
                                        || (
                                        Math.abs(distance - bestDistance) <= EPSILON
                                                && (
                                                y < best.y()
                                                        || (
                                                        y == best.y()
                                                                && x < best.x()
                                                )
                                        )
                                )
                        )
                )) {
                    best = candidate;
                    bestDistance = distance;
                    bestRowDistance = rowDistance;
                }
            }
        }

        if (best == null) {
            throw invalid(
                    "Sơ đồ không còn đủ khoảng trống trong vùng tọa độ 0–1800.");
        }

        return best;
    }

    /**
     * Sửa sơ đồ: giữ nguyên các kệ không chồng (kệ id nhỏ được ưu tiên), dời các kệ bị chồng tới chỗ trống gần nhất.
     *
     * @param racks các kệ
     * @param tiers các tầng
     * @return bản sao các kệ với tọa độ mới
     */
    public static List<Map<String, Object>> normalize(
            List<Map<String, Object>> racks,
            List<Map<String, Object>> tiers) {
        var sorted = racks.stream()
                .map(r -> box(r, tiers))
                .sorted(Comparator.comparingInt(Box::id))
                .toList();

        var placed = new ArrayList<Box>();
        var deferred = new ArrayList<Box>();

        for (var r : sorted) {
            (collision(r, placed).isPresent()
                    ? deferred
                    : placed).add(r);
        }

        for (var r : deferred) {
            placed.add(free(r, placed));
        }

        return racks.stream()
                .map(r -> {
                    var b = placed.stream()
                            .filter(p -> p.id() == num(r, "rack_id"))
                            .findFirst()
                            .orElseThrow();

                    Map<String, Object> copy = new LinkedHashMap<>(r);
                    copy.put("coordinate_x", b.x());
                    copy.put("coordinate_y", b.y());

                    return copy;
                })
                .toList();
    }

    /**
     * Bắt buộc kệ đang lưu không chồng lên kệ nào khác.
     *
     * @param candidate kệ đang lưu
     * @param racks     các kệ đang có
     * @param tiers     các tầng
     * @throws ApiException 400 "Vị trí này chồng lên kệ ..."
     */
    public static void requireFree(
            Map<String, Object> candidate,
            List<Map<String, Object>> racks,
            List<Map<String, Object>> tiers) {
        var conflict = collision(
                box(candidate, tiers),
                racks.stream()
                        .map(r -> box(r, tiers))
                        .toList());

        if (conflict.isPresent()) {
            var other = racks.stream()
                    .filter(r ->
                            num(r, "rack_id") == conflict.get().id())
                    .findFirst()
                    .orElseThrow();

            throw invalid(
                    "Vị trí này chồng lên kệ "
                            + other.get("rack_code")
                            + ". Hãy để cách kệ khác ít nhất 24 px.");
        }
    }
}