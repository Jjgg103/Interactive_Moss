package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.*;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.GridLayout;
import java.awt.Insets;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

/**
 * Ventana de observación del solapamiento: el espectro de la aleación (todas las fases en una
 * sola muestra, calculado por Nexus) y el de cada fase en su color. No se editan las fases: son
 * las de los últimos espectros generados en las ventanas de simulación cuando se pulsó
 * «Solapar espectros». Solo se eligen la fracción de volumen de cada fase, el espesor total y
 * el eje X, que por defecto abarca los de todas las ventanas (Nexus recalcula en ese intervalo).
 */
public class VentanaSolapamiento extends JInternalFrame {
    private final int numero;
    private final List<ParametrosFase> fases;
    private final RangoVelocidad rango;

    private final GraficoSolapamiento grafico = new GraficoSolapamiento();
    private final List<JSpinner> spinnersFraccion = new ArrayList<>();
    private final JSpinner spinnerEspesor;
    private final JLabel lblSuma = new JLabel();
    private final JLabel lblEstado = new JLabel();
    private final JButton btnRecalcular = new JButton("Recalcular");
    private final JButton btnExportar = new JButton("Exportar datos…");
    private final JButton btnImagen = new JButton("Guardar imagen…");
    private final DefaultTableModel modeloTabla;

    // Lo que se calculó por última vez (fracciones normalizadas a 1)
    private CalcularSolapamiento.Resultado resultado;
    private double[] fraccionesUsadas;
    private double espesorUsadoNm;

    public VentanaSolapamiento(int numero, List<ParametrosFase> fases) {
        super("", true, true, true, true);
        this.numero = numero;
        this.fases = List.copyOf(fases);
        double minimo = Double.POSITIVE_INFINITY, maximo = Double.NEGATIVE_INFINITY;
        for (ParametrosFase f : fases) {
            minimo = Math.min(minimo, f.velocidadMin());
            maximo = Math.max(maximo, f.velocidadMax());
        }
        rango = new RangoVelocidad(minimo, maximo);
        setFrameIcon(GraficoSolapamiento.icono(Color.BLACK, 12));
        StringBuilder titulo = new StringBuilder("Solapamiento " + numero + " (observación): ");
        for (int i = 0; i < fases.size(); i++) {
            titulo.append(i == 0 ? "" : " + ").append(fases.get(i).nombre());
        }
        setTitle(titulo.toString());

        // Espesor total por defecto: la media de los espesores (atravesados) de las ventanas
        double media = 0;
        for (ParametrosFase f : fases) media += f.espesorNm() / fases.size();
        spinnerEspesor = new JSpinner(new SpinnerNumberModel(redondear(media / 1000.0, 1), 0.1, 1000.0, 0.5));

        modeloTabla = new DefaultTableModel(new String[] {"", "Fase", "Modo", "B (T)", "θ campo (°)", "IS (mm/s)",
                "QS (mm/s)", "Ensanch.", "f", "Fracción (%)", "Área (mm/s)", "Área rel. (%)", "Prof. máx. (%)"}, 0) {
            @Override public boolean isCellEditable(int fila, int columna) { return false; }
            @Override public Class<?> getColumnClass(int columna) { return columna == 0 ? Icon.class : Object.class; }
        };
        JTable tabla = new JTable(modeloTabla);
        tabla.setFillsViewportHeight(true);
        tabla.getColumnModel().getColumn(0).setMaxWidth(26);
        tabla.getColumnModel().getColumn(1).setPreferredWidth(110);
        tabla.getColumnModel().getColumn(2).setPreferredWidth(100);
        tabla.setToolTipText("Área: absorción normalizada integrada en velocidad. Cada fase se calcula sola en su parte "
                + "de la muestra; la del total es menor que la suma de las fases por la saturación.");
        JScrollPane scrollTabla = new JScrollPane(tabla);
        scrollTabla.setPreferredSize(new Dimension(600, 24 * (fases.size() + 2)));

        JSplitPane division = new JSplitPane(JSplitPane.VERTICAL_SPLIT, grafico, scrollTabla);
        division.setResizeWeight(1.0);
        division.setBorder(BorderFactory.createEmptyBorder());

        JScrollPane scrollLateral = new JScrollPane(crearPanelLateral());
        scrollLateral.setBorder(BorderFactory.createEmptyBorder());
        scrollLateral.getVerticalScrollBar().setUnitIncrement(16);

        setLayout(new BorderLayout());
        add(division, BorderLayout.CENTER);
        add(scrollLateral, BorderLayout.EAST);
        pack();

        recalcular();
    }

    private JPanel crearPanelLateral() {
        JPanel lateral = new JPanel();
        lateral.setLayout(new BoxLayout(lateral, BoxLayout.Y_AXIS));
        lateral.setBorder(BorderFactory.createEmptyBorder(5, 5, 5, 5));

        // Composición: visibilidad y fracción de volumen de cada fase, y espesor de la muestra
        JPanel composicion = new JPanel(new GridBagLayout());
        composicion.setBorder(BorderFactory.createTitledBorder("Composición (fracción de volumen)"));
        GridBagConstraints c = new GridBagConstraints();
        c.insets = new Insets(2, 3, 2, 3);
        c.anchor = GridBagConstraints.WEST;
        double porDefecto = redondear(100.0 / fases.size(), 1);
        for (int i = 0; i < fases.size(); i++) {
            ParametrosFase f = fases.get(i);
            int indice = i;
            c.gridy = i;
            c.gridx = 0;
            composicion.add(new JLabel(GraficoSolapamiento.icono(GraficoSolapamiento.colorFase(f.numero()), 12)), c);
            c.gridx = 1;
            JCheckBox visible = new JCheckBox(f.nombre(), true);
            visible.setToolTipText("Muestra u oculta esta fase en el gráfico (" + f.modo() + ")");
            visible.addActionListener(e -> grafico.setFaseVisible(indice, visible.isSelected()));
            composicion.add(visible, c);
            c.gridx = 2;
            JSpinner spinner = new JSpinner(new SpinnerNumberModel(porDefecto, 0.0, 100.0, 1.0));
            spinner.setToolTipText("Porcentaje del volumen de la muestra que ocupa la fase");
            spinner.addChangeListener(e -> actualizarSuma());
            spinnersFraccion.add(spinner);
            composicion.add(spinner, c);
            c.gridx = 3;
            composicion.add(new JLabel("%"), c);
        }
        c.gridy = fases.size();
        c.gridx = 0;
        c.gridwidth = 4;
        composicion.add(lblSuma, c);
        c.gridy++;
        c.gridwidth = 2;
        composicion.add(new JLabel("Espesor total (µm):"), c);
        c.gridx = 2;
        c.gridwidth = 2;
        spinnerEspesor.setToolTipText("Espesor que atraviesa el haz en la muestra completa; cada fase ocupa su fracción");
        composicion.add(spinnerEspesor, c);
        c.gridy++;
        c.gridx = 0;
        c.gridwidth = 4;
        c.fill = GridBagConstraints.HORIZONTAL;
        JButton botonRango = new JButton(rango.descripcion());
        botonRango.setToolTipText("Intervalo de velocidades del solapamiento (las ventanas de simulación conservan el suyo)");
        botonRango.addActionListener(e -> {
            if (rango.mostrarDialogo(this)) {
                botonRango.setText(rango.descripcion());
                recalcular();
            }
        });
        composicion.add(botonRango, c);
        c.gridy++;
        c.gridx = 0;
        c.gridwidth = 4;
        c.fill = GridBagConstraints.HORIZONTAL;
        btnRecalcular.setToolTipText("Vuelve a calcular con Nexus con estas fracciones y este espesor");
        btnRecalcular.addActionListener(e -> recalcular());
        composicion.add(btnRecalcular, c);
        actualizarSuma();
        lateral.add(composicion);

        // Vista
        JPanel vista = new JPanel(new GridLayout(0, 1));
        vista.setBorder(BorderFactory.createTitledBorder("Vista"));
        JCheckBox normalizar = new JCheckBox("Normalizar al fondo no resonante", true);
        normalizar.setToolTipText("Divide cada curva por su transmisión sin absorción resonante: todas valen 1 fuera de las líneas");
        normalizar.addActionListener(e -> grafico.setNormalizar(normalizar.isSelected()));
        JCheckBox separar = new JCheckBox("Separar las fases", false);
        separar.setToolTipText("Dibuja las fases escalonadas debajo del total, cada una con su línea base");
        separar.addActionListener(e -> grafico.setSeparar(separar.isSelected()));
        JCheckBox total = new JCheckBox("Mostrar el total (aleación)", true);
        total.addActionListener(e -> grafico.setMostrarTotal(total.isSelected()));
        vista.add(normalizar);
        vista.add(separar);
        vista.add(total);
        lateral.add(vista);

        // Exportar
        JPanel exportar = new JPanel(new GridLayout(0, 1, 0, 4));
        exportar.setBorder(BorderFactory.createTitledBorder("Exportar"));
        btnExportar.setToolTipText("Guarda velocidad, total y fases (absolutas y normalizadas) en un archivo de texto");
        btnExportar.addActionListener(e -> exportarDatos());
        btnImagen.setToolTipText("Guarda el gráfico como imagen PNG");
        btnImagen.addActionListener(e -> guardarImagen());
        exportar.add(btnExportar);
        exportar.add(btnImagen);
        lateral.add(exportar);

        JPanel estado = new JPanel(new BorderLayout());
        estado.setBorder(BorderFactory.createTitledBorder("Cálculo"));
        estado.add(lblEstado, BorderLayout.CENTER);
        lateral.add(estado);
        lateral.add(Box.createVerticalGlue());
        lblEstado.setPreferredSize(new Dimension(260, 110));
        lblEstado.setVerticalAlignment(JLabel.TOP);

        // Todos los bloques con el mismo ancho
        for (Component comp : lateral.getComponents()) {
            if (comp instanceof JComponent j) {
                j.setAlignmentX(Component.LEFT_ALIGNMENT);
                j.setMaximumSize(new Dimension(Integer.MAX_VALUE, j.getPreferredSize().height));
            }
        }
        return lateral;
    }

    private double[] leerFracciones() {
        double[] f = new double[fases.size()];
        for (int i = 0; i < f.length; i++) f[i] = ((Number) spinnersFraccion.get(i).getValue()).doubleValue();
        return f;
    }

    private void actualizarSuma() {
        double suma = 0;
        for (double f : leerFracciones()) suma += f;
        lblSuma.setText(Math.abs(suma - 100) < 1e-6
                ? "Suma: 100 %"
                : String.format("<html>Suma: %.1f %% <i>(se normaliza a 100 %%)</i></html>", suma));
    }

    private void recalcular() {
        double[] fracciones = leerFracciones();
        double suma = 0;
        for (double f : fracciones) suma += f;
        if (suma <= 0) {
            JOptionPane.showMessageDialog(this, "Al menos una fase debe tener una fracción mayor que 0.",
                    "Solapamiento", JOptionPane.WARNING_MESSAGE);
            return;
        }
        double[] normalizadas = new double[fracciones.length];
        for (int i = 0; i < fracciones.length; i++) normalizadas[i] = fracciones[i] / suma;
        double espesorNm = ((Number) spinnerEspesor.getValue()).doubleValue() * 1000.0;
        double velocidadMin = rango.getMinimo(), velocidadMax = rango.getMaximo();

        btnRecalcular.setEnabled(false);
        btnExportar.setEnabled(false);
        btnImagen.setEnabled(false);
        lblEstado.setText("<html>Calculando con Nexus…</html>");
        long inicio = System.currentTimeMillis();
        new SwingWorker<CalcularSolapamiento.Resultado, Void>() {
            @Override
            protected CalcularSolapamiento.Resultado doInBackground() throws Exception {
                return CalcularSolapamiento.calcular(fases, normalizadas, espesorNm,
                        velocidadMin, velocidadMax, "Solapamiento_" + numero);
            }

            @Override
            protected void done() {
                btnRecalcular.setEnabled(true);
                try {
                    resultado = get();
                    fraccionesUsadas = normalizadas;
                    espesorUsadoNm = espesorNm;
                    mostrarResultado((System.currentTimeMillis() - inicio) / 1000.0);
                    btnExportar.setEnabled(true);
                    btnImagen.setEnabled(true);
                } catch (Exception ex) {
                    Throwable causa = ex instanceof ExecutionException && ex.getCause() != null ? ex.getCause() : ex;
                    lblEstado.setText("<html><font color='#b00000'>Error en el cálculo</font></html>");
                    JOptionPane.showMessageDialog(VentanaSolapamiento.this,
                        "Error al calcular el solapamiento:\n" + causa.getMessage(),
                        "Error", JOptionPane.ERROR_MESSAGE);
                }
            }
        }.execute();
    }

    private void mostrarResultado(double segundos) {
        List<String> nombres = new ArrayList<>();
        List<Color> colores = new ArrayList<>();
        for (int i = 0; i < fases.size(); i++) {
            nombres.add(String.format("%s · %.1f %%", fases.get(i).nombre(), fraccionesUsadas[i] * 100));
            colores.add(GraficoSolapamiento.colorFase(fases.get(i).numero()));
        }
        grafico.setDatos(resultado, nombres, colores);

        // Tabla: parámetros de cada fase, su área de absorción y su profundidad; al final, el total
        double[] v = resultado.velocidades();
        double[] areas = new double[fases.size()];
        double sumaAreas = 0;
        for (int i = 0; i < fases.size(); i++) {
            areas[i] = area(v, resultado.fases()[i], resultado.fasesFondo()[i]);
            sumaAreas += areas[i];
        }
        modeloTabla.setRowCount(0);
        for (int i = 0; i < fases.size(); i++) {
            ParametrosFase f = fases.get(i);
            modeloTabla.addRow(new Object[] {
                GraficoSolapamiento.icono(GraficoSolapamiento.colorFase(f.numero()), 12),
                f.nombre(), f.modo(),
                fmt(f.campoMagnetico(), 2), f.isotropico() ? "polvo" : fmt(f.campoTheta(), 1),
                fmt(f.isomerShift(), 3), fmt(f.cuadrupolo(), 3), fmt(f.ensanchamiento(), 2), fmt(f.lambMoessbauer(), 3),
                fmt(fraccionesUsadas[i] * 100, 1), fmt(areas[i], 4),
                sumaAreas > 0 ? fmt(areas[i] / sumaAreas * 100, 1) : "—",
                fmt(profundidad(resultado.fases()[i], resultado.fasesFondo()[i]) * 100, 2)
            });
        }
        double areaTotal = area(v, resultado.total(), resultado.totalFondo());
        modeloTabla.addRow(new Object[] {
            GraficoSolapamiento.icono(Color.BLACK, 12), "Total (aleación)", "", "", "", "", "", "", "",
            fmt(100, 1), fmt(areaTotal, 4), "", fmt(profundidad(resultado.total(), resultado.totalFondo()) * 100, 2)
        });

        StringBuilder sb = new StringBuilder("<html>");
        sb.append(String.format("Isótopo %s · %d fases<br>", fases.get(0).isotopo(), fases.size()));
        sb.append(String.format("Espesor total %.1f µm · %d canales<br>", espesorUsadoNm / 1000.0, v.length));
        sb.append(String.format("v de %.2f a %.2f mm/s<br>", v[0], v[v.length - 1]));
        if (sumaAreas > 0) {
            // Con muestras delgadas vale 1; la saturación lo baja
            sb.append(String.format("Área total / Σ fases = %.3f<br>", areaTotal / sumaAreas));
        }
        sb.append(String.format("<font color='gray'>Calculado en %.1f s</font></html>", segundos));
        lblEstado.setText(sb.toString());
    }

    // ∫ (1 - T/T_fondo) dv por trapecios (mm/s)
    private static double area(double[] v, double[] t, double[] fondo) {
        double a = 0;
        for (int i = 1; i < v.length; i++) {
            a += 0.5 * ((1 - t[i] / fondo[i]) + (1 - t[i - 1] / fondo[i - 1])) * (v[i] - v[i - 1]);
        }
        return a;
    }

    // Mayor absorción normalizada, 1 - T/T_fondo
    private static double profundidad(double[] t, double[] fondo) {
        double p = 0;
        for (int i = 0; i < t.length; i++) p = Math.max(p, 1 - t[i] / fondo[i]);
        return p;
    }

    private void exportarDatos() {
        JFileChooser selector = new JFileChooser();
        selector.setDialogTitle("Exportar el solapamiento");
        selector.setSelectedFile(new File("solapamiento_" + numero + ".txt"));
        if (selector.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File archivo = selector.getSelectedFile();
        if (!archivo.getName().contains(".")) archivo = new File(archivo.getPath() + ".txt");

        try {
            escribirDatos(archivo);
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "No se pudo guardar:\n" + ex.getMessage(),
                    "Error de I/O", JOptionPane.ERROR_MESSAGE);
            return;
        }
        JOptionPane.showMessageDialog(this, "Datos guardados en:\n" + archivo.getAbsolutePath());
    }

    // Velocidad, total y fases (absolutas y normalizadas), con la composición en líneas que empiezan por #
    void escribirDatos(File archivo) throws IOException {
        double[] v = resultado.velocidades();
        try (PrintWriter out = new PrintWriter(archivo, StandardCharsets.UTF_8)) {
            // Cabecera con la composición (líneas con #) y una fila de nombres de columna
            out.printf(Locale.ROOT, "# Solapamiento %d: isótopo %s, espesor total %.4f µm, %d canales%n",
                    numero, fases.get(0).isotopo(), espesorUsadoNm / 1000.0, v.length);
            out.println("# Cada fase se calcula sola en su parte de la muestra (fracción × espesor total).");
            out.println("# Normalizado: dividido por la transmisión sin absorción resonante (fondo).");
            StringBuilder cabecera = new StringBuilder("velocidad total total_normalizado");
            for (int i = 0; i < fases.size(); i++) {
                ParametrosFase f = fases.get(i);
                out.printf(Locale.ROOT, "# fase%d: %s (%s), %s, fracción %.2f %%, B %.3f T, IS %.4f mm/s, QS %.4f mm/s, f %.4f%n",
                        i + 1, f.nombre(), f.isotopo(), f.modo(), fraccionesUsadas[i] * 100, f.campoMagnetico(),
                        f.isomerShift(), f.cuadrupolo(), f.lambMoessbauer());
                cabecera.append(" fase").append(i + 1).append(" fase").append(i + 1).append("_normalizada");
            }
            out.println(cabecera);
            for (int k = 0; k < v.length; k++) {
                StringBuilder fila = new StringBuilder();
                fila.append(String.format(Locale.ROOT, "%.6f %.8f %.8f", v[k], resultado.total()[k],
                        resultado.total()[k] / resultado.totalFondo()[k]));
                for (int i = 0; i < fases.size(); i++) {
                    fila.append(String.format(Locale.ROOT, " %.8f %.8f", resultado.fases()[i][k],
                            resultado.fases()[i][k] / resultado.fasesFondo()[i][k]));
                }
                out.println(fila);
            }
        }
    }

    private void guardarImagen() {
        JFileChooser selector = new JFileChooser();
        selector.setDialogTitle("Guardar el gráfico");
        selector.setSelectedFile(new File("solapamiento_" + numero + ".png"));
        if (selector.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) return;
        File archivo = selector.getSelectedFile();
        if (!archivo.getName().toLowerCase().endsWith(".png")) archivo = new File(archivo.getPath() + ".png");
        try {
            grafico.guardarImagen(archivo);
            JOptionPane.showMessageDialog(this, "Imagen guardada en:\n" + archivo.getAbsolutePath());
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "No se pudo guardar:\n" + ex.getMessage(),
                    "Error de I/O", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static String fmt(double x, int decimales) {
        return String.format("%." + decimales + "f", x);
    }

    private static double redondear(double x, int decimales) {
        double m = Math.pow(10, decimales);
        return Math.round(x * m) / m;
    }
}
