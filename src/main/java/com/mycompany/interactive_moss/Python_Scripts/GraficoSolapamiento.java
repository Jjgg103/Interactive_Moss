package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Stroke;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import javax.swing.Icon;
import javax.swing.JPanel;

/**
 * Gráfico de la ventana de solapamiento: el espectro de cada fase en su color y el de la
 * aleación (total) en negro y más grueso. Al pasar el ratón muestra los valores en esa velocidad.
 *
 * Vistas:
 * - Normalizada: cada curva dividida por su fondo no resonante, así todas valen 1 fuera de las
 *   líneas y se comparan las profundidades. Sin normalizar se ve la transmisión absoluta.
 * - Separada: las fases se dibujan escalonadas debajo del total, cada una con su línea base.
 */
public class GraficoSolapamiento extends JPanel {
    // Colores de las ventanas (Okabe-Ito y algunos más): distinguibles también con daltonismo
    private static final Color[] PALETA = {
        new Color(0, 114, 178), new Color(213, 94, 0), new Color(0, 158, 115), new Color(204, 121, 167),
        new Color(230, 159, 0), new Color(86, 180, 233), new Color(140, 86, 75), new Color(117, 112, 179),
        new Color(102, 166, 30), new Color(166, 118, 29)
    };
    private static final Color COLOR_TOTAL = Color.BLACK;
    private static final int IZQ = 75, DER = 20, ARR = 20, ABA = 50;

    private CalcularSolapamiento.Resultado datos;
    private List<String> nombres = new ArrayList<>();
    private List<Color> colores = new ArrayList<>();
    private boolean[] visibles = new boolean[0];
    private boolean normalizar = true;
    private boolean separar = false;
    private boolean mostrarTotal = true;
    private int cursorX = -1;

    public GraficoSolapamiento() {
        setBackground(Color.WHITE);
        setPreferredSize(new Dimension(800, 450));
        setMinimumSize(new Dimension(300, 200));
        MouseAdapter raton = new MouseAdapter() {
            @Override public void mouseMoved(MouseEvent e) { cursorX = e.getX(); repaint(); }
            @Override public void mouseExited(MouseEvent e) { cursorX = -1; repaint(); }
        };
        addMouseMotionListener(raton);
        addMouseListener(raton);
    }

    // Color de la ventana número n (1, 2, ...)
    public static Color colorFase(int numero) {
        return PALETA[(numero - 1) % PALETA.length];
    }

    // Cuadrado del color dado, para títulos de ventana, casillas y tablas
    public static Icon icono(Color color, int lado) {
        return new Icon() {
            @Override public void paintIcon(Component c, Graphics g, int x, int y) {
                g.setColor(color);
                g.fillRect(x, y, lado, lado);
                g.setColor(color.darker());
                g.drawRect(x, y, lado - 1, lado - 1);
            }
            @Override public int getIconWidth() { return lado; }
            @Override public int getIconHeight() { return lado; }
        };
    }

    // nombres: texto de la leyenda de cada fase (p. ej. "#1 Fe · 60 %")
    public void setDatos(CalcularSolapamiento.Resultado datos, List<String> nombres, List<Color> colores) {
        this.datos = datos;
        this.nombres = nombres;
        this.colores = colores;
        if (visibles.length != nombres.size()) {
            visibles = new boolean[nombres.size()];
            java.util.Arrays.fill(visibles, true);
        }
        repaint();
    }

    public void setFaseVisible(int i, boolean visible) { visibles[i] = visible; repaint(); }
    public void setNormalizar(boolean b) { normalizar = b; repaint(); }
    public void setSeparar(boolean b) { separar = b; repaint(); }
    public void setMostrarTotal(boolean b) { mostrarTotal = b; repaint(); }

    // --- Series que se dibujan ---

    private double[] total() {
        return normalizar ? dividir(datos.total(), datos.totalFondo()) : datos.total();
    }

    private double[] fase(int i) {
        return normalizar ? dividir(datos.fases()[i], datos.fasesFondo()[i]) : datos.fases()[i];
    }

    private static double[] dividir(double[] a, double[] b) {
        double[] r = new double[a.length];
        for (int i = 0; i < a.length; i++) r[i] = a[i] / b[i];
        return r;
    }

    // Línea base de una serie: 1 normalizada, el fondo no resonante (máximo del fondo) sin normalizar
    private double base(double[] fondo) {
        if (normalizar) return 1.0;
        double m = Double.NEGATIVE_INFINITY;
        for (double x : fondo) m = Math.max(m, x);
        return m;
    }

    // Desplazamiento vertical de cada fase en la vista separada (0 en la superpuesta)
    private double[] desplazamientos() {
        int n = nombres.size();
        double[] d = new double[n];
        if (!separar) return d;
        // Paso: la mayor profundidad de las curvas visibles, con un margen
        double paso = profundidad(total(), base(datos.totalFondo()));
        for (int i = 0; i < n; i++) {
            if (visibles[i]) paso = Math.max(paso, profundidad(fase(i), base(datos.fasesFondo()[i])));
        }
        paso = paso * 1.15 + 1e-6;
        int k = mostrarTotal ? 1 : 0;
        for (int i = 0; i < n; i++) {
            if (visibles[i]) d[i] = -paso * k++;
        }
        return d;
    }

    private static double profundidad(double[] serie, double base) {
        double min = Double.POSITIVE_INFINITY;
        for (double x : serie) min = Math.min(min, x);
        return base - min;
    }

    // --- Dibujo ---

    @Override
    protected void paintComponent(Graphics g) {
        super.paintComponent(g);
        pintar((Graphics2D) g, getWidth(), getHeight(), true);
    }

    // Guarda el gráfico tal como se ve, al doble de resolución y sin el cursor
    public void guardarImagen(File archivo) throws IOException {
        int w = Math.max(getWidth(), 400), h = Math.max(getHeight(), 250);
        BufferedImage img = new BufferedImage(w * 2, h * 2, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = img.createGraphics();
        g.scale(2, 2);
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        pintar(g, w, h, false);
        g.dispose();
        ImageIO.write(img, "png", archivo);
    }

    private void pintar(Graphics2D g2, int w, int h, boolean conCursor) {
        g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        FontMetrics fm = g2.getFontMetrics();
        if (datos == null) {
            String texto = "Calculando el solapamiento…";
            g2.setColor(Color.GRAY);
            g2.drawString(texto, (w - fm.stringWidth(texto)) / 2, h / 2);
            return;
        }

        double[] v = datos.velocidades();
        double[] d = desplazamientos();
        double[] tot = total();

        // Rango Y de lo visible, con un 5 % de margen
        double yMin = Double.POSITIVE_INFINITY, yMax = Double.NEGATIVE_INFINITY;
        if (mostrarTotal) {
            for (double x : tot) { yMin = Math.min(yMin, x); yMax = Math.max(yMax, x); }
        }
        for (int i = 0; i < nombres.size(); i++) {
            if (!visibles[i]) continue;
            for (double x : fase(i)) { yMin = Math.min(yMin, x + d[i]); yMax = Math.max(yMax, x + d[i]); }
        }
        if (!Double.isFinite(yMin)) { yMin = 0; yMax = 1; }
        double margen = Math.max((yMax - yMin) * 0.05, 1e-4);
        yMin -= margen;
        yMax += margen;
        double xMin = v[0], xMax = v[v.length - 1];

        int ancho = w - IZQ - DER, alto = h - ARR - ABA;
        Escala esc = new Escala(xMin, xMax, yMin, yMax, IZQ, ARR, ancho, alto);

        // Cuadrícula y marcas
        g2.setColor(new Color(232, 232, 232));
        double[] marcasX = marcas(xMin, xMax, 10);
        double[] marcasY = marcas(yMin, yMax, 8);
        for (double x : marcasX) g2.drawLine(esc.px(x), ARR, esc.px(x), ARR + alto);
        for (double y : marcasY) g2.drawLine(IZQ, esc.py(y), IZQ + ancho, esc.py(y));
        g2.setColor(Color.DARK_GRAY);
        g2.drawRect(IZQ, ARR, ancho, alto);
        int decX = decimales(marcasX), decY = decimales(marcasY);
        for (double x : marcasX) {
            String s = String.format("%." + decX + "f", x);
            g2.drawLine(esc.px(x), ARR + alto, esc.px(x), ARR + alto + 4);
            g2.drawString(s, esc.px(x) - fm.stringWidth(s) / 2, ARR + alto + 17);
        }
        for (double y : marcasY) {
            String s = String.format("%." + decY + "f", y);
            g2.drawLine(IZQ - 4, esc.py(y), IZQ, esc.py(y));
            g2.drawString(s, IZQ - 7 - fm.stringWidth(s), esc.py(y) + fm.getAscent() / 2 - 2);
        }
        String tituloX = "Velocidad (mm/s)";
        g2.drawString(tituloX, IZQ + (ancho - fm.stringWidth(tituloX)) / 2, h - 12);
        String tituloY = normalizar ? "Transmisión normalizada" : "Transmisión";
        Graphics2D gy = (Graphics2D) g2.create();
        gy.rotate(-Math.PI / 2);
        gy.drawString(tituloY, -(ARR + (alto + fm.stringWidth(tituloY)) / 2), 16);
        gy.dispose();

        Graphics2D gc = (Graphics2D) g2.create();
        gc.clipRect(IZQ + 1, ARR + 1, ancho - 1, alto - 1);
        // Líneas base (discontinuas): la del total y, en la vista separada, la de cada fase
        Stroke discontinua = new BasicStroke(1f, BasicStroke.CAP_BUTT, BasicStroke.JOIN_MITER, 10f, new float[] {5f, 4f}, 0f);
        gc.setStroke(discontinua);
        if (mostrarTotal) {
            gc.setColor(Color.GRAY);
            int y = esc.py(base(datos.totalFondo()));
            gc.drawLine(IZQ, y, IZQ + ancho, y);
        }
        for (int i = 0; i < nombres.size(); i++) {
            if (!visibles[i] || (!separar && normalizar && mostrarTotal)) continue;
            gc.setColor(colores.get(i));
            int y = esc.py(base(datos.fasesFondo()[i]) + d[i]);
            gc.drawLine(IZQ, y, IZQ + ancho, y);
        }
        // Fases y, encima, el total
        gc.setStroke(new BasicStroke(1.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 0; i < nombres.size(); i++) {
            if (!visibles[i]) continue;
            gc.setColor(colores.get(i));
            gc.draw(curva(esc, v, fase(i), d[i]));
        }
        if (mostrarTotal) {
            gc.setStroke(new BasicStroke(2.6f, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            gc.setColor(COLOR_TOTAL);
            gc.draw(curva(esc, v, tot, 0));
        }
        gc.dispose();

        boolean leyendaAbajo = pintarLeyenda(g2, fm, esc, v, tot, d, ancho, alto);
        if (conCursor && cursorX >= IZQ && cursorX <= IZQ + ancho) {
            // El recuadro de valores, en la mitad contraria a la leyenda
            pintarCursor(g2, fm, esc, v, tot, d, ancho, alto, !leyendaAbajo);
        }
    }

    private static Path2D curva(Escala esc, double[] x, double[] y, double desplazamiento) {
        Path2D.Double p = new Path2D.Double();
        for (int i = 0; i < x.length; i++) {
            double px = esc.pxd(x[i]), py = esc.pyd(y[i] + desplazamiento);
            if (i == 0) p.moveTo(px, py); else p.lineTo(px, py);
        }
        return p;
    }

    // Leyenda en la esquina del gráfico que tapa menos curva; devuelve true si quedó abajo
    private boolean pintarLeyenda(Graphics2D g2, FontMetrics fm, Escala esc, double[] v, double[] tot,
                                  double[] d, int ancho, int alto) {
        List<String> textos = new ArrayList<>();
        List<Color> cols = new ArrayList<>();
        List<Float> grosores = new ArrayList<>();
        if (mostrarTotal) { textos.add("Total (aleación)"); cols.add(COLOR_TOTAL); grosores.add(2.6f); }
        for (int i = 0; i < nombres.size(); i++) {
            if (visibles[i]) { textos.add(nombres.get(i)); cols.add(colores.get(i)); grosores.add(1.6f); }
        }
        if (textos.isEmpty()) return false;
        int anchoTexto = 0;
        for (String t : textos) anchoTexto = Math.max(anchoTexto, fm.stringWidth(t));
        int linea = fm.getHeight() + 2, muestra = 26;
        int w = anchoTexto + muestra + 22, h = textos.size() * linea + 8;

        // Esquinas candidatas (arriba derecha, abajo derecha, arriba izquierda, abajo izquierda):
        // se cuentan los puntos de las curvas visibles que caerían dentro de cada una
        List<double[]> series = new ArrayList<>();
        List<Double> despl = new ArrayList<>();
        if (mostrarTotal) { series.add(tot); despl.add(0.0); }
        for (int i = 0; i < nombres.size(); i++) {
            if (visibles[i]) { series.add(fase(i)); despl.add(d[i]); }
        }
        int[][] esquinas = {
            {IZQ + ancho - 10 - w, ARR + 10}, {IZQ + ancho - 10 - w, ARR + alto - 10 - h},
            {IZQ + 10, ARR + 10}, {IZQ + 10, ARR + alto - 10 - h}
        };
        int mejor = 0, menos = Integer.MAX_VALUE;
        for (int e = 0; e < esquinas.length; e++) {
            int cuenta = 0;
            for (int s = 0; s < series.size(); s++) {
                for (int k = 0; k < v.length; k++) {
                    int px = esc.px(v[k]), py = esc.py(series.get(s)[k] + despl.get(s));
                    if (px >= esquinas[e][0] && px <= esquinas[e][0] + w && py >= esquinas[e][1] && py <= esquinas[e][1] + h) cuenta++;
                }
            }
            if (cuenta < menos) { menos = cuenta; mejor = e; }
        }
        int x = esquinas[mejor][0], y = esquinas[mejor][1];
        g2.setColor(new Color(255, 255, 255, 225));
        g2.fillRoundRect(x, y, w, h, 8, 8);
        g2.setColor(Color.LIGHT_GRAY);
        g2.drawRoundRect(x, y, w, h, 8, 8);
        for (int i = 0; i < textos.size(); i++) {
            int yl = y + 4 + i * linea + linea / 2;
            g2.setColor(cols.get(i));
            g2.setStroke(new BasicStroke(grosores.get(i), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
            g2.drawLine(x + 8, yl, x + 8 + muestra, yl);
            g2.setColor(Color.BLACK);
            g2.drawString(textos.get(i), x + 14 + muestra, yl + fm.getAscent() / 2 - 2);
        }
        g2.setStroke(new BasicStroke(1f));
        return mejor % 2 == 1;
    }

    // Línea vertical en el ratón y recuadro con los valores (sin desplazar) en el canal más cercano
    private void pintarCursor(Graphics2D g2, FontMetrics fm, Escala esc, double[] v, double[] tot,
                              double[] d, int ancho, int alto, boolean abajo) {
        double vel = esc.vx(cursorX);
        int k = 0;
        for (int i = 1; i < v.length; i++) {
            if (Math.abs(v[i] - vel) < Math.abs(v[k] - vel)) k = i;
        }
        int x = esc.px(v[k]);
        g2.setColor(new Color(120, 120, 120, 160));
        g2.drawLine(x, ARR, x, ARR + alto);

        List<String> textos = new ArrayList<>();
        List<Color> cols = new ArrayList<>();
        textos.add(String.format("v = %.3f mm/s", v[k]));
        cols.add(null);
        if (mostrarTotal) {
            textos.add(String.format("Total: %.5f", tot[k]));
            cols.add(COLOR_TOTAL);
            g2.setColor(COLOR_TOTAL);
            g2.fillOval(x - 3, esc.py(tot[k]) - 3, 7, 7);
        }
        for (int i = 0; i < nombres.size(); i++) {
            if (!visibles[i]) continue;
            double valor = fase(i)[k];
            textos.add(String.format("%s: %.5f", nombres.get(i), valor));
            cols.add(colores.get(i));
            g2.setColor(colores.get(i));
            g2.fillOval(x - 3, esc.py(valor + d[i]) - 3, 7, 7);
        }
        int anchoTexto = 0;
        for (String t : textos) anchoTexto = Math.max(anchoTexto, fm.stringWidth(t));
        int linea = fm.getHeight();
        int w = anchoTexto + 26, h = textos.size() * linea + 8;
        // A la derecha del cursor, o a la izquierda si no cabe
        int bx = x + 12 + w > IZQ + ancho ? x - 12 - w : x + 12;
        int by = abajo ? ARR + alto - h - 10 : ARR + 10;
        g2.setColor(new Color(255, 255, 240, 235));
        g2.fillRoundRect(bx, by, w, h, 8, 8);
        g2.setColor(Color.GRAY);
        g2.drawRoundRect(bx, by, w, h, 8, 8);
        for (int i = 0; i < textos.size(); i++) {
            int yl = by + 4 + i * linea + fm.getAscent();
            if (cols.get(i) != null) {
                g2.setColor(cols.get(i));
                g2.fillRect(bx + 7, yl - fm.getAscent() + 3, 9, 9);
            }
            g2.setColor(Color.BLACK);
            g2.setFont(i == 0 ? g2.getFont().deriveFont(Font.BOLD) : g2.getFont().deriveFont(Font.PLAIN));
            g2.drawString(textos.get(i), bx + 20, yl);
        }
        g2.setFont(g2.getFont().deriveFont(Font.PLAIN));
    }

    // Marcas "redondas" (1, 2 o 5 × 10^n) entre min y max, como mucho unas n
    private static double[] marcas(double min, double max, int n) {
        double paso = Math.pow(10, Math.floor(Math.log10((max - min) / n)));
        for (double m : new double[] {1, 2, 5, 10}) {
            if ((max - min) / (paso * m) <= n) { paso *= m; break; }
        }
        List<Double> lista = new ArrayList<>();
        for (double x = Math.ceil(min / paso) * paso; x <= max + paso * 1e-9; x += paso) {
            lista.add(Math.abs(x) < paso * 1e-9 ? 0.0 : x);
        }
        double[] r = new double[lista.size()];
        for (int i = 0; i < r.length; i++) r[i] = lista.get(i);
        return r;
    }

    // Decimales necesarios para distinguir marcas consecutivas
    private static int decimales(double[] marcas) {
        if (marcas.length < 2) return 2;
        double paso = marcas[1] - marcas[0];
        return Math.max(0, Math.min(6, (int) Math.ceil(-Math.log10(paso) - 1e-9)));
    }

    // Conversión entre datos y píxeles
    private record Escala(double xMin, double xMax, double yMin, double yMax, int x0, int y0, int ancho, int alto) {
        double pxd(double x) { return x0 + (x - xMin) / (xMax - xMin) * ancho; }
        double pyd(double y) { return y0 + alto - (y - yMin) / (yMax - yMin) * alto; }
        int px(double x) { return (int) Math.round(pxd(x)); }
        int py(double y) { return (int) Math.round(pyd(y)); }
        double vx(int px) { return xMin + (px - x0) / (double) ancho * (xMax - xMin); }
    }
}
