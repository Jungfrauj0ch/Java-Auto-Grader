package ui.gui;

import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.util.ArrayList;
import java.util.List;

import javax.swing.JComponent;
import javax.swing.UIManager;

/** Horizontal bars for values in 0..1, e.g. facility per sub-question. */
final class BarChart extends JComponent {

    private static final long serialVersionUID = 1L;
    private static final int ROW = 24;

    /** One bar: label, value 0..1 (NaN for no data), and text shown after the bar. */
    record Bar(String label, double value, String note) {
    }

    private final String title;
    private transient List<Bar> bars = new ArrayList<>();

    BarChart(String title) {
        this.title = title;
        setPreferredSize(new Dimension(360, 200));
    }

    void setBars(List<Bar> newBars) {
        bars = List.copyOf(newBars);
        setPreferredSize(new Dimension(360, 36 + ROW * Math.max(1, bars.size())));
        revalidate();
        repaint();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(UIManager.getColor("Panel.background"));
        g.fillRect(0, 0, getWidth(), getHeight());
        FontMetrics fm = g.getFontMetrics();

        g.setColor(UIManager.getColor("Label.foreground"));
        g.drawString(title, 8, fm.getAscent() + 4);
        if (bars.isEmpty()) {
            g.setColor(Ui.MUTED);
            g.drawString("No data", 8, 40);
            g.dispose();
            return;
        }

        int labelW = bars.stream().mapToInt(b -> fm.stringWidth(b.label())).max().orElse(40) + 16;
        int noteW = bars.stream().mapToInt(b -> fm.stringWidth(b.note())).max().orElse(40) + 12;
        int barMax = Math.max(40, getWidth() - labelW - noteW - 8);

        for (int i = 0; i < bars.size(); i++) {
            Bar bar = bars.get(i);
            int y = 28 + i * ROW;
            g.setColor(UIManager.getColor("Label.foreground"));
            g.drawString(bar.label(), 8, y + fm.getAscent());
            g.setColor(new java.awt.Color(0, 0, 0, 20));
            g.fillRect(labelW, y + 2, barMax, ROW - 8);
            if (!Double.isNaN(bar.value())) {
                g.setColor(Ui.forFraction(bar.value()));
                g.fillRect(labelW, y + 2, (int) Math.round(barMax * Math.max(0, Math.min(1, bar.value()))), ROW - 8);
            }
            g.setColor(Ui.MUTED);
            g.drawString(bar.note(), labelW + barMax + 8, y + fm.getAscent());
        }
        g.dispose();
    }
}
