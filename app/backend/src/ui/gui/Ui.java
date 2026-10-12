package ui.gui;

import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JTable;
import javax.swing.SwingConstants;
import javax.swing.UIManager;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import grading.GradeStatus;
import grading.MarkMath;
import grading.TestOutcome;

/** Colours, renderers and a read-only table model shared by the GUI panels. */
final class Ui {

    static final Color GOOD = new Color(0x2E7D32);
    static final Color WARN = new Color(0xB26A00);
    static final Color BAD = new Color(0xC62828);
    static final Color ACCENT = new Color(0x1565C0);
    static final Color ACCENT_LIGHT = new Color(0x90CAF9);
    static final Color CURVE = new Color(0xE65100);
    static final Color MUTED = new Color(0x616161);

    private Ui() {
    }

    static Color forFraction(double fraction) {
        if (Double.isNaN(fraction)) {
            return MUTED;
        }
        if (fraction >= 0.85 - 1e-9) {
            return GOOD;
        }
        return fraction >= 0.35 ? WARN : BAD;
    }

    static Color forStatus(GradeStatus status) {
        switch (status) {
            case FULL_MARKS:
                return GOOD;
            case PARTIAL:
                return WARN;
            default:
                return BAD;
        }
    }

    static Color forOutcome(TestOutcome outcome) {
        switch (outcome) {
            case PASSED:
                return GOOD;
            case NOT_RUN:
                return MUTED;
            default:
                return BAD;
        }
    }

    static Font bold(Font font, float size) {
        return font.deriveFont(Font.BOLD, size);
    }

    static Font monospace() {
        Font base = UIManager.getFont("TextArea.font");
        return new Font(Font.MONOSPACED, Font.PLAIN, base == null ? 12 : base.getSize());
    }

    static String pct(double fraction) {
        return Double.isNaN(fraction) ? "-" : String.format("%.0f%%", fraction * 100);
    }

    static String dp(double value) {
        return Double.isNaN(value) ? "-" : String.format("%.2f", value);
    }

    static JLabel caption(String text) {
        JLabel label = new JLabel(text);
        label.setForeground(MUTED);
        label.setBorder(BorderFactory.createEmptyBorder(8, 2, 4, 2));
        return label;
    }

    /** Right-aligns numbers and shows marks without a trailing ".0". */
    static final class NumberRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        private final transient Function<Object, Color> colour;

        NumberRenderer(Function<Object, Color> colour) {
            this.colour = colour;
            setHorizontalAlignment(SwingConstants.RIGHT);
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                boolean focused, int row, int column) {
            String text = value instanceof Double d ? MarkMath.format(d) : value == null ? "" : value.toString();
            Component c = super.getTableCellRendererComponent(table, text, selected, focused, row, column);
            if (!selected) {
                Color fg = colour == null ? null : colour.apply(table.getModel()
                        .getValueAt(table.convertRowIndexToModel(row), table.convertColumnIndexToModel(column)));
                c.setForeground(fg == null ? table.getForeground() : fg);
            }
            return c;
        }
    }

    /** Colours text cells with a per-row function, e.g. by status. */
    static final class ColourRenderer extends DefaultTableCellRenderer {
        private static final long serialVersionUID = 1L;

        private final transient Function<Integer, Color> colourForModelRow;

        ColourRenderer(Function<Integer, Color> colourForModelRow) {
            this.colourForModelRow = colourForModelRow;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean selected,
                boolean focused, int row, int column) {
            Component c = super.getTableCellRendererComponent(table, value, selected, focused, row, column);
            if (!selected) {
                Color fg = colourForModelRow.apply(table.convertRowIndexToModel(row));
                c.setForeground(fg == null ? table.getForeground() : fg);
            }
            return c;
        }
    }

    /** Immutable table model over rows of objects; numeric columns sort numerically. */
    static final class RowsModel extends AbstractTableModel {
        private static final long serialVersionUID = 1L;

        private final transient List<String> columns;
        private final transient List<Class<?>> types;
        private transient List<Object[]> rows = new ArrayList<>();

        RowsModel(List<String> columns, List<Class<?>> types) {
            this.columns = List.copyOf(columns);
            this.types = List.copyOf(types);
        }

        void setRows(List<Object[]> newRows) {
            rows = new ArrayList<>(newRows);
            fireTableDataChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return columns.get(column);
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return types.get(column);
        }

        @Override
        public Object getValueAt(int row, int column) {
            return rows.get(row)[column];
        }
    }
}
