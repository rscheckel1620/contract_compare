package org.contractcompare.document;

import java.util.*;
import org.w3c.dom.Node;

/** Reads displayed field results once and preserves hidden text as separate review material. */
final class WordParagraphText {
    static final String W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";

    record Extra(String text, String method) {}

    private static class Field {
        StringBuilder instruction = new StringBuilder();
        StringBuilder text = new StringBuilder();
        boolean result;
    }

    final StringBuilder text = new StringBuilder();
    final List<Extra> extras = new ArrayList<>();
    private final Deque<Field> fields = new ArrayDeque<>();
    private final boolean margin;

    WordParagraphText(Node paragraph, boolean margin) {
        this.margin = margin;
        children(paragraph, false);
        while (!fields.isEmpty()) finishField();
    }

    private String attr(Node node, String name) {
        Node value =
                node.getAttributes() == null ? null : node.getAttributes().getNamedItemNS(W, name);
        return value == null ? "" : value.getNodeValue();
    }

    private String nodeText(Node node) {
        var value = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            if (child.getNodeType() == Node.TEXT_NODE
                    || child.getNodeType() == Node.CDATA_SECTION_NODE)
                value.append(child.getNodeValue());
            else value.append(nodeText(child));
        return value.toString();
    }

    private void children(Node node, boolean hidden) {
        for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
            visit(child, hidden);
    }

    private void visit(Node node, boolean hidden) {
        String name = node.getLocalName();
        if (name == null) return;
        if ("AlternateContent".equals(name)) {
            // Choice and Fallback are two representations of the same drawing.
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
                if ("Choice".equals(child.getLocalName())
                        || "Fallback".equals(child.getLocalName())) {
                    children(child, hidden);
                    break;
                }
            return;
        }
        if (!W.equals(node.getNamespaceURI())) {
            children(node, hidden);
            return;
        }
        if (Set.of("rPr", "pPr", "delText").contains(name)) return;
        if (name.equals("r")) {
            for (Node child = node.getFirstChild(); child != null; child = child.getNextSibling())
                if ("rPr".equals(child.getLocalName()))
                    for (Node prop = child.getFirstChild();
                            prop != null;
                            prop = prop.getNextSibling())
                        if ("vanish".equals(prop.getLocalName()))
                            hidden = !Set.of("0", "false", "off").contains(attr(prop, "val"));
            children(node, hidden);
        } else if (name.equals("t")) append(nodeText(node), hidden);
        else if (name.equals("tab")) append("\t", hidden);
        else if (name.equals("br") || name.equals("cr")) append("\n", hidden);
        else if (name.equals("instrText")) {
            if (!fields.isEmpty()) fields.peek().instruction.append(nodeText(node));
        } else if (name.equals("fldChar")) {
            switch (attr(node, "fldCharType")) {
                case "begin" -> fields.push(new Field());
                case "separate" -> {
                    if (!fields.isEmpty()) fields.peek().result = true;
                }
                case "end" -> {
                    if (!fields.isEmpty()) finishField();
                }
                default -> {}
            }
        } else if (name.equals("fldSimple")) {
            Field f = new Field();
            f.instruction.append(attr(node, "instr"));
            f.result = true;
            fields.push(f);
            children(node, hidden);
            finishField();
        } else {
            children(node, hidden);
            if (name.equals("p")) append("\n", hidden);
        }
    }

    private void append(String value, boolean hidden) {
        if (hidden) {
            if (!value.isBlank()) extras.add(new Extra(value, "HIDDEN_TEXT"));
        } else if (fields.isEmpty()) text.append(value);
        else if (fields.peek().result) fields.peek().text.append(value);
    }

    private void finishField() {
        Field f = fields.pop();
        String instruction = f.instruction.toString().strip().toUpperCase(Locale.ROOT);
        if (margin && instruction.matches("(PAGE|NUMPAGES)(\\s.*)?"))
            extras.add(new Extra(f.text.toString(), "PAGE_NUMBER"));
        else append(f.text.toString(), false);
    }
}
