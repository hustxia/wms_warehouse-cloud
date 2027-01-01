package com.wms_warehouse.pda.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import com.wms_warehouse.pda.entity.WmsBarcodeRule;
import com.wms_warehouse.pda.mapper.WmsBarcodeRuleMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * V3.1 F-01：条码生成 / 解析 / 校验位（NONE / MOD10-Luhn / MOD37）。
 *
 * <p>格式：{@code prefix + [yyyyMMdd] + seq(seqLen) + [checkDigit]}。
 * 流水号由单行条件 UPDATE 原子递增，并发生成不撞码。
 */
@Service
public class BarcodeService {

    @Autowired
    private WmsBarcodeRuleMapper ruleMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Transactional(rollbackFor = Exception.class)
    public Map<String, Object> generate(String ruleCode) {
        WmsBarcodeRule rule = ruleMapper.selectOne(new LambdaQueryWrapper<WmsBarcodeRule>()
                .eq(WmsBarcodeRule::getRuleCode, ruleCode)
                .eq(WmsBarcodeRule::getStatus, 1));
        if (rule == null) {
            throw new BusinessException(BizCode.FIELD_READONLY, "条码规则不存在或已停用：" + ruleCode);
        }
        int updated = jdbcTemplate.update(
                "UPDATE wms_barcode_rule SET current_seq = current_seq + 1 WHERE id = ? AND status = 1 AND deleted = 0",
                rule.getId());
        if (updated != 1) {
            throw new BusinessException(BizCode.FIELD_READONLY, "条码规则不可用：" + ruleCode);
        }
        Long seq = jdbcTemplate.queryForObject("SELECT current_seq FROM wms_barcode_rule WHERE id = ?", Long.class, rule.getId());
        String datePart = Integer.valueOf(1).equals(rule.getIncludeDate())
                ? LocalDate.now().format(DateTimeFormatter.ofPattern(safeDateFormat(rule.getDateFormat()))) : "";
        String seqPart = String.format("%0" + Math.max(1, rule.getSeqLen()) + "d", seq);
        String payload = rule.getPrefix() + datePart + seqPart;
        String code = payload + checkDigit(rule.getCheckDigit(), payload);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("barcode", code);
        out.put("ruleCode", rule.getRuleCode());
        out.put("docType", rule.getDocType());
        out.put("seq", String.valueOf(seq));
        return out;
    }

    public Map<String, Object> parse(String barcode) {
        if (barcode == null || barcode.isBlank()) {
            throw new BusinessException(BizCode.FIELD_READONLY, "条码不能为空");
        }
        String code = barcode.trim();
        List<WmsBarcodeRule> rules = ruleMapper.selectList(new LambdaQueryWrapper<WmsBarcodeRule>()
                .eq(WmsBarcodeRule::getStatus, 1));
        for (WmsBarcodeRule rule : rules) {
            String prefix = rule.getPrefix();
            if (prefix == null || !code.startsWith(prefix)) {
                continue;
            }
            int checkLen = "NONE".equalsIgnoreCase(rule.getCheckDigit()) ? 0 : 1;
            int dateLen = Integer.valueOf(1).equals(rule.getIncludeDate()) ? 8 : 0;
            int seqLen = Math.max(1, rule.getSeqLen() == null ? 6 : rule.getSeqLen());
            int expectedLen = prefix.length() + dateLen + seqLen + checkLen;
            if (code.length() != expectedLen) {
                throw new BusinessException(BizCode.FIELD_READONLY, "条码长度不符，规则：" + rule.getRuleCode());
            }
            String payload = code.substring(0, code.length() - checkLen);
            String actualCheck = checkLen == 0 ? "" : code.substring(code.length() - 1);
            String expectedCheck = checkDigit(rule.getCheckDigit(), payload);
            if (!expectedCheck.equals(actualCheck)) {
                throw new BusinessException(BizCode.FIELD_READONLY, "条码校验失败");
            }
            String datePart = dateLen == 0 ? "" : code.substring(prefix.length(), prefix.length() + dateLen);
            String seqPart = code.substring(prefix.length() + dateLen, code.length() - checkLen);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("ruleCode", rule.getRuleCode());
            out.put("docType", rule.getDocType());
            out.put("payload", payload);
            out.put("date", datePart);
            out.put("seq", seqPart);
            out.put("checkDigitValid", true);
            return out;
        }
        throw new BusinessException(BizCode.FIELD_READONLY, "未知条码规则：" + code);
    }

    /** MOD10 使用 Luhn 算法；MOD37 使用 36 进制加权和取模，校验字符为 0-9A-Z。 */
    public static String checkDigit(String type, String payload) {
        if (type == null || "NONE".equalsIgnoreCase(type)) {
            return "";
        }
        if ("MOD10".equalsIgnoreCase(type)) {
            int sum = 0;
            boolean doubleDigit = true;
            for (int i = payload.length() - 1; i >= 0; i--) {
                int d = digitOf(payload.charAt(i));
                if (doubleDigit) {
                    d *= 2;
                    if (d > 9) d -= 9;
                }
                sum += d;
                doubleDigit = !doubleDigit;
            }
            return String.valueOf((10 - (sum % 10)) % 10);
        }
        if ("MOD37".equalsIgnoreCase(type)) {
            int sum = 0;
            for (int i = 0; i < payload.length(); i++) {
                int v = Character.digit(payload.charAt(i), 36);
                if (v < 0) v = payload.charAt(i) % 36;
                sum += v * (i + 1);
            }
            // 36 进制加权和取模，校验字符限定 0-9A-Z；不能用 %37（余数 36 会让 Character.forDigit(36,36) 返回 NUL）
            int check = (36 - (sum % 36)) % 36;
            return String.valueOf(Character.forDigit(check, 36));
        }
        throw new BusinessException(BizCode.FIELD_READONLY, "不支持的校验位算法：" + type);
    }

    private static int digitOf(char c) {
        return Character.isDigit(c) ? c - '0' : c % 10;
    }

    private static String safeDateFormat(String fmt) {
        return fmt == null || fmt.isBlank() ? "yyyyMMdd" : fmt.replace("yyyy", "uuuu");
    }
}
