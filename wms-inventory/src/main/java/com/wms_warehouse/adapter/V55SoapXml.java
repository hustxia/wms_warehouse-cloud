package com.wms_warehouse.adapter;

import com.wms_warehouse.common.exception.BusinessException;
import com.wms_warehouse.common.result.BizCode;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * V5.5 M15-12 老 ERP SOAP Envelope 解析/序列化工具（独立适配层，禁用 XXE）。
 * 仅做 SOAP _xml ⇄ 标准业务载荷映射，不做 EDI 报文转换。
 */
public final class V55SoapXml {

    private V55SoapXml() {}

    public static Map<String, Object> parseEnvelope(String xml) {
        if (xml == null || xml.isBlank()) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SOAP Envelope 不能为空");
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(xml)));
            Element root = doc.getDocumentElement();
            if (root == null || !"Envelope".equalsIgnoreCase(local(root.getNodeName()))) {
                throw new BusinessException(BizCode.BIZ_FAIL, "不是合法的 SOAP Envelope");
            }
            Map<String, Object> out = new LinkedHashMap<>();
            String[] tags = {"extOrderNo", "warehouseId", "ownerId", "skuId", "locationId",
                    "batchNo", "qty", "supplierCode", "remark"};
            for (String tag : tags) {
                String v = firstText(doc, tag);
                if (v != null && !v.isEmpty()) out.put(tag, v);
            }
            return out;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            throw new BusinessException(BizCode.BIZ_FAIL, "SOAP XML 解析失败（已禁用外部实体）：" + e.getMessage());
        }
    }

    public static String responseEnvelope(String soapAction, String status, String docNo, String message) {
        return "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\">"
                + "<soap:Body><V55Response>"
                + "<soapAction>" + escape(soapAction) + "</soapAction>"
                + "<status>" + escape(status) + "</status>"
                + "<docNo>" + escape(docNo) + "</docNo>"
                + "<message>" + escape(message) + "</message>"
                + "</V55Response></soap:Body></soap:Envelope>";
    }

    private static String firstText(Document doc, String localName) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            if (nodes.item(i) instanceof Element e && localName.equalsIgnoreCase(local(e.getNodeName()))) {
                return e.getTextContent() == null ? null : e.getTextContent().trim();
            }
        }
        return null;
    }

    private static String local(String name) {
        int idx = name.indexOf(':');
        return idx >= 0 ? name.substring(idx + 1) : name;
    }

    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
