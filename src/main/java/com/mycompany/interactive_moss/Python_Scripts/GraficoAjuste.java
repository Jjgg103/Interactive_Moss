package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.geom.Path2D;
import javax.swing.JPanel;

/**
 * Gráfico de la verificación: el espectro experimental en puntos, el ajuste en negro y cada
 * componente en el color de GraficoSolapamiento.colorFase, con trazo discontinuo.
 * Todo normalizado por la línea base (transmisión relativa).
 */
public class GraficoAjuste extends JPanel {
    private static final int IZQ = 75, DER = 20, ARR = 20, ABA = 50;
    private static final Color COLOR_DATOS = new Color(120, 120, 120);

    private double[] velocidades;
    private VerificarEspectro.Modelo modelo;
    private String tituloX = "Velocidad (mm/s)";
    private int resaltado = -1;   // componente elegida en el editor: trazo continuo y más grueso

    public GraficoAjuste() {
        setBackground(Color.WHITE);
        setPreferredSize(new Dimension(800, 400));
        setMinimumSize(new Dimension(300, 150));
    }

    /**
     * Modelo a dibujar. escala: factor k de la velocidad (velocidad real = k · medida), 1 si la
     * escala es conocida; NaN si es libre y ninguna hipótesis la fijó (el eje queda en unidades medidas).
     */
    public void setModelo(double[] medidas, VerificarEspectro.Modelo modelo, double escala) {
        double k = Double.isNaN(escala) ? 1.0 : escala;
        velocidades = new double[medidas.length];
        for (int i = 0; i < medidas.length; i++) velocidades[i] = k * medidas[i];
        tituloX = Double.isNaN(escala) ? "Velocidad (unidades medidas: escala desconocida)"
                : escala == 1.0 ? "Velocidad (mm/s)" : String.format("Velocidad (mm/s, escala ajustada k = %.4f)", escala);
        this.modelo = modelo;
        repaint();
    }

    /** Componente que se dibuja resaltada (la que se edita), o -1 para ninguna. */
    public void setResaltado(int componente) {
        resaltado = componente;
        repaint();
    }

    /** Color del componente i (desde 0), el mismo que en la tabla de resultados. */
    public static Color colorComponente(int i) {
        return GraficoSolapamiento.colorFase(i + 1);
    }

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        if (modelo == null || velocidades.length < 2) return;
        Graphics2D g2 = (Graphics2D) g;
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);

        double[] v = velocidades;
        double xMin = v[0], xMax = v[v.length - 1];
        double yMin = Double.POSITIVE_INFINITY, yMax = Double.NEGATIVE_INFINITY;
        for (double y : modelo.datos()) { yMin = Math.min(yMin, y); yMax = Math.max(yMax, y); }
        for (double y : modelo.ajuste()) { yMin = Math.min(yMin, y); yMax = Math.max(yMax, y); }
        double margen = (yMax - yMin) * 0.05;
        yMin -= margen;
        yMax += margen;

        int ancho = getWidth() - IZQ - DER, alto = getHeight() - ARR - ABA;
        if (ancho < 10 || alto < 10) return;
        final double x0 = xMin, dx = xMax - xMin, y0 = yMin, dy = yMax - yMin;
        java.util.function.DoubleUnaryOperator px = x -> IZQ + (x - x0) / dx * ancho;
        java.util.function.DoubleUnaryOperator py = y -> ARR + (1 - (y - y0) / dy) * alto;

        // Cuadrícula, marcas y títulos
        FontMetrics fm = g2.getFontMetrics();
        for (int i = 0; i <= 10; i++) {
            int x = IZQ + i * ancho / 10;
            g2.setColor(new Color(225, 225, 225));
            g2.drawLine(x, ARR, x, ARR + alto);
            g2.setColor(Color.BLACK);
            String t = String.format("%.1f", xMin + i * dx / 10);
            g2.drawString(t, x - fm.stringWidth(t) / 2, ARR + alto + 15);
        }
        for (int i = 0; i <= 8; i++) {
            int y = ARR + alto - i * alto / 8;
            g2.setColor(new Color(225, 225, 225));
            g2.drawLine(IZQ, y, IZQ + ancho, y);
            g2.setColor(Color.BLACK);
            String t = String.format("%.3f", yMin + i * dy / 8);
            g2.drawString(t, IZQ - fm.stringWidth(t) - 6, y + fm.getAscent() / 2 - 2);
        }
        g2.drawRect(IZQ, ARR, ancho, alto);
        String tx = tituloX;
        g2.drawString(tx, IZQ + ancho / 2 - fm.stringWidth(tx) / 2, getHeight() - 12);
        String ty = "Transmisión relativa";
        int cx = 15, cy = ARR + alto / 2 + fm.stringWidth(ty) / 2;
        g2.rotate(-Math.PI / 2, cx, cy);
        g2.drawString(ty, cx, cy);
        g2.rotate(Math.PI / 2, cx, cy);

        g2.clipRect(IZQ, ARR, ancho + 1, alto + 1);
        // Datos
        g2.setColor(COLOR_DATOS);
        for (int i = 0; i < v.length; i++) {
            int x = (int) Math.round(px.applyAsDouble(v[i])), y = (int) Math.round(py.applyAsDouble(modelo.datos()[i]));
            g2.fillOval(x - 2, y - 2, 4, 4);
        }
        // Componentes (discontinuos) y ajuste total encima
        Stroke discontinuo = new BasicStroke(1.5f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND, 1f, new float[] {6f, 4f}, 0f);
        for (int k = 0; k < modelo.curvas().length; k++) {
            g2.setColor(colorComponente(k));
            g2.setStroke(k == resaltado ? new BasicStroke(2.6f) : discontinuo);
            g2.draw(curva(v, modelo.curvas()[k], px, py));
        }
        g2.setColor(Color.BLACK);
        g2.setStroke(new BasicStroke(1.8f));
        g2.draw(curva(v, modelo.ajuste(), px, py));
    }

    private static Path2D curva(double[] x, double[] y, java.util.function.DoubleUnaryOperator px,
                                java.util.function.DoubleUnaryOperator py) {
        Path2D.Double p = new Path2D.Double();
        p.moveTo(px.applyAsDouble(x[0]), py.applyAsDouble(y[0]));
        for (int i = 1; i < x.length; i++) p.lineTo(px.applyAsDouble(x[i]), py.applyAsDouble(y[i]));
        return p;
    }
}
