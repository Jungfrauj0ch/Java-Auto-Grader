package ui.gui;

import java.awt.BasicStroke;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Path2D;

import javax.swing.JComponent;
import javax.swing.UIManager;

import analytics.Histogram;
import analytics.Statistics;

/** Bar chart of the score distribution with a fitted normal (bell) curve, mean and median markers. */
final class HistogramChart extends JComponent {

    private static final long serialVersionUID = 1L;
    private static final int LEFT = 44;
    private static final int RIGHT = 16;
    private static final int TOP = 28;
    private static final int BOTTOM = 40;

    private transient Histogram histogram;
    private transient Statistics stats;

    HistogramChart() {
        setPreferredSize(new Dimension(520, 280));
        setMinimumSize(new Dimension(300, 200));
        setToolTipText("");
    }

    void setData(Histogram histogram, Statistics percents) {
        this.histogram = histogram;
        this.stats = percents;
        repaint();
    }

    @Override
    public String getToolTipText(java.awt.event.MouseEvent e) {
        if (histogram == null) {
            return null;
        }
        int plotW = getWidth() - LEFT - RIGHT;
        int bin = (int) ((e.getX() - LEFT) / (plotW / (double) histogram.bins()));
        if (bin < 0 || bin >= histogram.bins()) {
            return null;
        }
        return String.format("%s%%: %d student(s), bell curve expects %.1f", histogram.label(bin),
                histogram.count(bin), histogram.expected(bin));
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        Graphics2D g = (Graphics2D) graphics.create();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        g.setColor(UIManager.getColor("Panel.background"));
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setColor(UIManager.getColor("Label.foreground"));
        FontMetrics fm = g.getFontMetrics();

        if (histogram == null || histogram.total() == 0) {
            String msg = "No results yet - grade submissions or open a saved run";
            g.setColor(Ui.MUTED);
            g.drawString(msg, (getWidth() - fm.stringWidth(msg)) / 2, getHeight() / 2);
            g.dispose();
            return;
        }

        int plotW = getWidth() - LEFT - RIGHT;
        int plotH = getHeight() - TOP - BOTTOM;
        int bins = histogram.bins();
        double binW = plotW / (double) bins;
        int yMax = Math.max(1, (int) Math.ceil(Math.max(histogram.maxCount(), histogram.maxExpected())));

        // y grid and labels
        int step = Math.max(1, (int) Math.ceil(yMax / 5.0));
        for (int y = 0; y <= yMax; y += step) {
            int py = TOP + plotH - (int) Math.round(y / (double) yMax * plotH);
            g.setColor(new java.awt.Color(0, 0, 0, 25));
            g.drawLine(LEFT, py, LEFT + plotW, py);
            g.setColor(Ui.MUTED);
            String label = String.valueOf(y);
            g.drawString(label, LEFT - 6 - fm.stringWidth(label), py + fm.getAscent() / 2 - 1);
        }

        // bars
        for (int i = 0; i < bins; i++) {
            int h = (int) Math.round(histogram.count(i) / (double) yMax * plotH);
            int x = LEFT + (int) Math.round(i * binW) + 2;
            int w = Math.max(1, (int) Math.round(binW) - 4);
            g.setColor(Ui.ACCENT_LIGHT);
            g.fillRect(x, TOP + plotH - h, w, h);
            g.setColor(Ui.ACCENT);
            g.drawRect(x, TOP + plotH - h, w, h);
            if (histogram.count(i) > 0) {
                String n = String.valueOf(histogram.count(i));
                g.drawString(n, x + (w - fm.stringWidth(n)) / 2, TOP + plotH - h - 3);
            }
        }

        // smooth normal curve, scaled to "students per bin"
        double sd = stats.stdDev();
        if (sd > 0) {
            Path2D curve = new Path2D.Double();
            double width = histogram.width();
            for (int px = 0; px <= plotW; px++) {
                double x = histogram.binStart(0) + px / (double) plotW * (histogram.binEnd(bins - 1) - histogram.binStart(0));
                double z = (x - stats.mean()) / sd;
                double perBin = histogram.total() * width * Math.exp(-0.5 * z * z) / (sd * Math.sqrt(2 * Math.PI));
                double py = TOP + plotH - perBin / yMax * plotH;
                if (px == 0) {
                    curve.moveTo(LEFT + px, py);
                } else {
                    curve.lineTo(LEFT + px, py);
                }
            }
            g.setColor(Ui.CURVE);
            g.setStroke(new BasicStroke(2f));
            g.draw(curve);
        }

        // mean and median markers
        marker(g, fm, stats.mean(), "mean " + Math.round(stats.mean()) + "%", Ui.CURVE, plotW, plotH, 0);
        marker(g, fm, stats.median(), "median " + Math.round(stats.median()) + "%", Ui.GOOD, plotW, plotH,
                fm.getHeight());

        // x axis
        g.setStroke(new BasicStroke(1f));
        g.setColor(Ui.MUTED);
        g.drawLine(LEFT, TOP + plotH, LEFT + plotW, TOP + plotH);
        for (int i = 0; i <= bins; i++) {
            double edge = i < bins ? histogram.binStart(i) : histogram.binEnd(bins - 1);
            String label = Math.round(edge) + "";
            int x = LEFT + (int) Math.round(i * binW);
            g.drawString(label, x - fm.stringWidth(label) / 2, TOP + plotH + fm.getAscent() + 4);
        }
        String axis = "Score (% of maximum)";
        g.drawString(axis, LEFT + (plotW - fm.stringWidth(axis)) / 2, getHeight() - 6);
        g.dispose();
    }

    private void marker(Graphics2D g, FontMetrics fm, double value, String label, java.awt.Color colour,
            int plotW, int plotH, int labelOffset) {
        if (Double.isNaN(value)) {
            return;
        }
        double span = histogram.binEnd(histogram.bins() - 1) - histogram.binStart(0);
        int x = LEFT + (int) Math.round((value - histogram.binStart(0)) / span * plotW);
        g.setColor(colour);
        g.setStroke(new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {5f, 4f}, 0f));
        g.drawLine(x, TOP - 4, x, TOP + plotH);
        int textX = Math.min(Math.max(LEFT, x + 4), LEFT + plotW - fm.stringWidth(label));
        g.drawString(label, textX, TOP - 8 + labelOffset);
    }
}
