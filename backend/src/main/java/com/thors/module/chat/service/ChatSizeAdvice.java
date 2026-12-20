package com.thors.module.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.common.ApiException;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.dto.SizeGuide;
import com.thors.module.fitting.dto.SizeRecommendation;
import com.thors.module.fitting.entity.BodyProfile;
import com.thors.module.fitting.entity.SizeChartRow;
import com.thors.module.fitting.repository.BodyProfileRepository;
import com.thors.module.fitting.service.SizeGuideService;
import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * Số đo và gợi ý size cho trợ lý AI: chỉ đọc "Số đo của tôi" của chính khách đang chat và gọi lại bộ gợi ý size của
 * trang sản phẩm ({@link SizeGuideService}), nên kết quả trong chat giống kết quả trên trang sản phẩm.
 */
@Component
public class ChatSizeAdvice {
    private static final ObjectMapper JSON = new ObjectMapper();

    static final String NO_PROFILE =
            "Khách chưa lưu số đo. Hỏi khách chiều cao và cân nặng, hoặc mời khách lưu ở mục Số đo của tôi trong tài khoản.";
    static final String NEED_BOTH = "Cần cả chiều cao và cân nặng để gợi ý size. Hỏi khách phần còn thiếu.";

    private static final Map<String, String> GENDER = Map.of("MALE", "Nam", "FEMALE", "Nữ");
    private static final Map<String, String> FIT = Map.of("SLIM", "Ôm", "REGULAR", "Vừa", "LOOSE", "Rộng");
    private static final Map<String, String> CONFIDENCE =
            Map.of("HIGH", "vừa mọi số đo", "MEDIUM", "lệch ít", "LOW", "lệch nhiều, có thể không hợp dáng");
    private static final Map<String, String> MEASURE_STATUS =
            Map.of("FIT", "vừa", "TIGHT", "chật", "LOOSE", "rộng", "SHORT", "đồ có thể ngắn", "LONG", "đồ có thể dài");

    /** Số đo khách nói trong chat; null = không nói. */
    public record Given(Double height, Double weight, Double chest, Double waist, Double hip, Double foot) {}

    private final BodyProfileRepository profiles;
    private final SizeGuideService guides;

    public ChatSizeAdvice(BodyProfileRepository profiles, SizeGuideService guides) {
        this.profiles = profiles;
        this.guides = guides;
    }

    /** Số đo khách đã lưu ở "Số đo của tôi"; số đo chưa nhập thì không có trong kết quả. */
    ObjectNode measurements(int customerId) {
        ObjectNode out = JSON.createObjectNode();
        Optional<BodyProfile> saved = profiles.findByUserId(customerId);
        if (saved.isEmpty()) return out.put("note", NO_PROFILE);
        BodyProfile p = saved.get();
        if (p.gender() != null) out.put("gender", GENDER.getOrDefault(p.gender(), p.gender()));
        put(out, "height", p.heightCm(), " cm");
        put(out, "weight", p.weightKg(), " kg");
        put(out, "chest", p.chestCm(), " cm");
        put(out, "waist", p.waistCm(), " cm");
        put(out, "hip", p.hipCm(), " cm");
        put(out, "foot_length", p.footLengthCm(), " cm");
        if (p.fitPreference() != null) out.put("fit_preference", FIT.getOrDefault(p.fitPreference(), p.fitPreference()));
        return out;
    }

    /**
     * Gợi ý size của một sản phẩm. Khách nói chiều cao / cân nặng trong chat thì chỉ dùng số đo khách nói (có thể đang
     * hỏi mua cho người khác); không nói thì dùng số đo đã lưu, thêm các vòng đo khách vừa nói (nếu có).
     */
    ObjectNode suggest(int customerId, int productId, Given given) {
        boolean other = given.height() != null || given.weight() != null;
        if (other && (given.height() == null || given.weight() == null)) return JSON.createObjectNode().put("error", NEED_BOTH);
        BodyProfile saved = other ? null : profiles.findByUserId(customerId).orElse(null);
        BodyProfileRequest body = other
                ? new BodyProfileRequest(null, decimal(given.height()), decimal(given.weight()), decimal(given.chest()),
                        decimal(given.waist()), decimal(given.hip()), decimal(given.foot()), null)
                : saved == null
                        ? null
                        : new BodyProfileRequest(saved.gender(), saved.heightCm(), saved.weightKg(),
                                or(given.chest(), saved.chestCm()), or(given.waist(), saved.waistCm()), or(given.hip(), saved.hipCm()),
                                or(given.foot(), saved.footLengthCm()), saved.fitPreference());

        SizeGuide guide;
        try {
            guide = guides.guide(productId, null, body);
        } catch (ApiException e) {
            return JSON.createObjectNode().put("error", e.getMessage()); // không có sản phẩm, hoặc số đo ngoài khoảng hợp lệ
        }

        ObjectNode out = JSON.createObjectNode().put("product_id", productId);
        if (guide.chart().isEmpty()) return out.put("note", "Sản phẩm này chưa có bảng size nên không gợi ý được.");
        if (guide.standard()) out.put("estimate", "Sản phẩm chưa có bảng size riêng, đang dùng bảng size chuẩn nên chỉ là ước lượng.");
        ArrayNode chart = out.putArray("size_chart");
        for (SizeChartRow r : guide.chart()) {
            ObjectNode n = chart.addObject().put("size", r.sizeLabel());
            range(n, "height", r.heightMin(), r.heightMax(), " cm");
            range(n, "weight", r.weightMin(), r.weightMax(), " kg");
            range(n, "chest", r.chestMin(), r.chestMax(), " cm");
            range(n, "waist", r.waistMin(), r.waistMax(), " cm");
            range(n, "hip", r.hipMin(), r.hipMax(), " cm");
            range(n, "foot_length", r.footMin(), r.footMax(), " cm");
        }
        if (body == null) return out.put("note", NO_PROFILE);

        out.put("based_on", other ? "số đo khách nói trong chat" : "số đo khách đã lưu");
        SizeRecommendation rec = guide.recommendation();
        if (rec == null || rec.recommendedSize() == null)
            return out.put("note", "SHOES".equals(guide.kind())
                    ? "Cần chiều dài bàn chân (cm) để gợi ý size giày dép. Hỏi khách số đo này."
                    : "Số đo hiện có không so được với bảng size của sản phẩm này.");
        out.put("recommended_size", rec.recommendedSize())
                .put("match", CONFIDENCE.getOrDefault(rec.confidence(), rec.confidence()))
                .put("in_stock", rec.inStock());
        if (rec.alternativeSize() != null) out.put("nearest_size_in_stock", rec.alternativeSize());
        ObjectNode details = out.putObject("details");
        for (var d : rec.sizes().get(0).details()) details.put(d.label(), MEASURE_STATUS.getOrDefault(d.status(), d.status()));
        return out;
    }

    private static BigDecimal decimal(Double v) {
        return v == null ? null : BigDecimal.valueOf(v);
    }

    /** Ưu tiên số đo khách vừa nói, không có thì lấy số đã lưu. */
    private static BigDecimal or(Double given, BigDecimal saved) {
        return given == null ? saved : decimal(given);
    }

    /** 170.0 -> "170". */
    private static String text(BigDecimal v) {
        return v.stripTrailingZeros().toPlainString();
    }

    /** Ghi một số đo kèm đơn vị; chưa có thì bỏ qua. */
    private static void put(ObjectNode n, String key, BigDecimal v, String unit) {
        if (v != null) n.put(key, text(v) + unit);
    }

    /** Ghi một khoảng số đo "từ - đến" của bảng size. */
    private static void range(ObjectNode n, String key, BigDecimal min, BigDecimal max, String unit) {
        if (min != null && max != null) n.put(key, text(min) + " - " + text(max) + unit);
    }
}
