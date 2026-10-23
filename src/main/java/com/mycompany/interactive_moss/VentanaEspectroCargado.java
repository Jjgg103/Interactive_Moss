package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.GraficoAjuste;
import com.mycompany.interactive_moss.Python_Scripts.GraficoSolapamiento;
import com.mycompany.interactive_moss.Python_Scripts.SpectrumPanel;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Componente;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Modelo;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.FlowLayout;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.BorderFactory;
import javax.swing.DefaultComboBoxModel;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.table.DefaultTableModel;

/**
 * Una ventana del escritorio con un espectro cargado de un archivo de texto. El archivo puede
 * tener dos columnas o más (velocidad e intensidad; el resto se ignora) o una sola (cuentas por
 * canal); las líneas que no son números (cabeceras, comentarios) se ignoran.
 *
 * A la izquierda, los datos experimentales (PanelDatosExperimentales): lo que no se conozca se
 * deja libre. «Verificar» comprueba si el espectro se explica con los materiales de la
 * biblioteca (ver VerificarEspectro); si hay descomposiciones alternativas casi igual de
 * buenas, se pueden ver todas. Lo que no coincide se puede añadir a la biblioteca.
 */
public class VentanaEspectroCargado extends JInternalFrame {
    private static final AtomicInteger contador = new AtomicInteger();
    private static final Color VERDE = new Color(0, 130, 60), NARANJA = new Color(200, 110, 0), ROJO = new Color(190, 30, 30);

    private final File archivo;
    private final int numero = contador.incrementAndGet();
    private final PanelDatosExperimentales datos;

    private final JButton botonVerificar = new JButton("Verificar (" + VerificarEspectro.ISOTOPO + ")");
    private final JButton botonAnadir = new JButton("Añadir a la biblioteca...");
    private final JComboBox<String> comboModelo = new JComboBox<>();
    private final JLabel lblModelo = new JLabel("Descomposición:");
    private final JLabel lblEstado = new JLabel(" ");
    private final JLabel lblVeredicto = new JLabel();
    private final JLabel lblDetalle = new JLabel();
    private final GraficoAjuste grafico = new GraficoAjuste();
    private final DefaultTableModel modeloTabla = new DefaultTableModel(
            new Object[] {"", "Tipo", "IS (mm/s)", "QS / 2ε (mm/s)", "B (T)", "Γ (mm/s)", "Área (%)", "Material", "Prob."}, 0) {
        @Override public boolean isCellEditable(int fila, int columna) { return false; }
        @Override public Class<?> getColumnClass(int columna) { return columna == 0 ? Icon.class : Object.class; }
    };
    private final JPanel panelCentro = new JPanel(new BorderLayout());
    private final JSplitPane panelResultado;
    private VerificarEspectro.Resultado ultimo;

    private VentanaEspectroCargado(File archivo, ArrayList<Double> x, ArrayList<Double> y, boolean porCanal) {
        super("Espectro cargado: " + archivo.getName(), true, true, true, true);
        this.archivo = archivo;
        this.datos = new PanelDatosExperimentales(archivo, porCanal);
        setToolTipText(archivo.getAbsolutePath());

        SpectrumPanel panel = new SpectrumPanel(x, y);
        panel.setColorLinea(Color.BLACK);
        if (porCanal) panel.setEjeX("Canal", "%.0f");
        panelCentro.add(panel, BorderLayout.CENTER);

        botonVerificar.setToolTipText("Descompone el espectro en singletes, dobletes y sextetes y los compara "
                + "con las huellas de los materiales de la biblioteca");
        botonVerificar.addActionListener(e -> verificar());
        botonAnadir.setToolTipText("Guarda los componentes sin identificar como un material nuevo de la biblioteca");
        botonAnadir.addActionListener(e -> anadirABiblioteca());
        comboModelo.setToolTipText("Descomposiciones que los datos no permiten distinguir (diferencia de BIC < 10)");
        comboModelo.addActionListener(e -> mostrarModelo());
        lblModelo.setVisible(false);
        comboModelo.setVisible(false);

        JPanel barra = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        barra.add(botonVerificar);
        barra.add(lblModelo);
        barra.add(comboModelo);
        barra.add(lblEstado);

        // Resultado de la verificación: gráfico del ajuste arriba, veredicto y componentes abajo
        JTable tabla = new JTable(modeloTabla);
        tabla.getColumnModel().getColumn(0).setMaxWidth(24);
        tabla.getColumnModel().getColumn(1).setPreferredWidth(60);
        tabla.getColumnModel().getColumn(7).setPreferredWidth(150);
        tabla.getColumnModel().getColumn(8).setPreferredWidth(45);
        tabla.setRowSelectionAllowed(false);
        JScrollPane scrollTabla = new JScrollPane(tabla);
        scrollTabla.setPreferredSize(new java.awt.Dimension(600, 100));
        lblVeredicto.setFont(lblVeredicto.getFont().deriveFont(java.awt.Font.BOLD));
        JPanel cabecera = new JPanel(new BorderLayout(8, 2));
        cabecera.add(lblVeredicto, BorderLayout.NORTH);
        cabecera.add(lblDetalle, BorderLayout.CENTER);
        JPanel botones = new JPanel(new FlowLayout(FlowLayout.RIGHT, 0, 0));
        botones.add(botonAnadir);
        cabecera.add(botones, BorderLayout.EAST);
        JPanel abajo = new JPanel(new BorderLayout(4, 4));
        abajo.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
        abajo.add(cabecera, BorderLayout.NORTH);
        abajo.add(scrollTabla, BorderLayout.CENTER);
        panelResultado = new JSplitPane(JSplitPane.VERTICAL_SPLIT, grafico, abajo);
        panelResultado.setResizeWeight(0.65);

        JScrollPane scrollDatos = new JScrollPane(datos, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollDatos.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Color.LIGHT_GRAY));
        scrollDatos.getVerticalScrollBar().setUnitIncrement(12);
        JSplitPane division = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scrollDatos, panelCentro);
        division.setResizeWeight(0);
        division.setDividerLocation(275);

        add(barra, BorderLayout.NORTH);
        add(division, BorderLayout.CENTER);
    }

    /**
     * Lee el archivo y crea la ventana. Lanza IOException si no se puede leer o si no tiene
     * al menos dos puntos.
     */
    public static VentanaEspectroCargado cargar(File archivo) throws IOException {
        // ISO-8859-1 acepta cualquier byte: las cabeceras con tildes de otros programas no fallan
        List<String> lineas = Files.readAllLines(archivo.toPath(), StandardCharsets.ISO_8859_1);
        ArrayList<Double> x = new ArrayList<>();
        ArrayList<Double> y = new ArrayList<>();
        int columnas = 0;   // las de la primera línea con datos: el resto debe tener las mismas
        for (String linea : lineas) {
            double[] valores = numeros(linea);
            if (valores == null) continue;
            if (columnas == 0) columnas = Math.min(valores.length, 2);
            if (valores.length < columnas) continue;
            if (columnas == 1) {
                x.add((double) (x.size() + 1));   // canales numerados desde 1
                y.add(valores[0]);
            } else {
                x.add(valores[0]);
                y.add(valores[1]);
            }
        }
        if (x.size() < 2) {
            throw new IOException("No se encontraron datos numéricos (hacen falta al menos dos puntos).");
        }
        return new VentanaEspectroCargado(archivo, x, y, columnas == 1);
    }

    // Los números de una línea separados por espacios, tabuladores, comas o punto y coma;
    // null si la línea está vacía o tiene algo que no es un número
    private static double[] numeros(String linea) {
        String limpia = linea.trim();
        if (limpia.isEmpty()) return null;
        String[] partes = limpia.split("[\\s,;]+");
        double[] valores = new double[partes.length];
        try {
            for (int i = 0; i < partes.length; i++) valores[i] = Double.parseDouble(partes[i]);
        } catch (NumberFormatException e) {
            return null;
        }
        return valores;
    }

    private void verificar() {
        List<String> argumentos;
        try {
            argumentos = datos.argumentos();
        } catch (IllegalArgumentException ex) {
            JOptionPane.showMessageDialog(this, ex.getMessage(), "Datos experimentales", JOptionPane.WARNING_MESSAGE);
            return;
        }
        botonVerificar.setEnabled(false);
        botonAnadir.setEnabled(false);
        lblEstado.setText("Verificando...");
        new SwingWorker<VerificarEspectro.Resultado, Void>() {
            @Override
            protected VerificarEspectro.Resultado doInBackground() throws Exception {
                return VerificarEspectro.verificar(archivo, argumentos, "Verificacion_" + numero);
            }

            @Override
            protected void done() {
                botonVerificar.setEnabled(true);
                lblEstado.setText(" ");
                try {
                    mostrar(get());
                } catch (ExecutionException ex) {
                    JOptionPane.showMessageDialog(VentanaEspectroCargado.this,
                            "No se pudo verificar el espectro:\n" + ex.getCause().getMessage(),
                            "Verificar", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }

    private void mostrar(VerificarEspectro.Resultado r) {
        ultimo = r;
        datos.setAnchuraCalibracion(r.info().get("calibracion_anchura"));
        DefaultComboBoxModel<String> opciones = new DefaultComboBoxModel<>();
        for (int k = 0; k < r.modelos().size(); k++) {
            Modelo m = r.modelos().get(k);
            opciones.addElement(k == 0 ? "La mejor (" + m.componentes().size() + " comp.)"
                    : String.format("Alternativa %d (%d comp., ΔBIC %.1f)", k, m.componentes().size(), m.deltaBic()));
        }
        comboModelo.setModel(opciones);
        lblModelo.setVisible(r.modelos().size() > 1);
        comboModelo.setVisible(r.modelos().size() > 1);
        mostrarModelo();

        if (panelResultado.getParent() == null) {
            panelCentro.removeAll();
            panelCentro.add(panelResultado, BorderLayout.CENTER);
            panelCentro.revalidate();
        }
        panelCentro.repaint();
    }

    private Modelo modeloElegido() {
        int k = Math.max(0, comboModelo.getSelectedIndex());
        return ultimo.modelos().get(Math.min(k, ultimo.modelos().size() - 1));
    }

    private void mostrarModelo() {
        if (ultimo == null) return;
        Modelo m = modeloElegido();
        grafico.setModelo(ultimo.velocidades(), m);

        modeloTabla.setRowCount(0);
        List<Componente> comps = m.componentes();
        Set<String> identificados = new LinkedHashSet<>();
        int sinIdentificar = 0;
        for (int i = 0; i < comps.size(); i++) {
            Componente c = comps.get(i);
            String material;
            if (c.material() != null) {
                identificados.add(c.material());
                long sitios = comps.stream().filter(o -> c.material().equals(o.material())).count();
                material = c.material() + (sitios > 1 ? " (sitio " + c.sitio() + ")" : "");
            } else {
                sinIdentificar++;
                material = "— sin identificar —";
            }
            modeloTabla.addRow(new Object[] {
                GraficoSolapamiento.icono(GraficoAjuste.colorComponente(i), 12), c.tipo(),
                conError(c.isomerShift(), c.sIsomerShift(), 3), conError(c.qs(), c.sQs(), 3),
                conError(c.campo(), c.sCampo(), 2), conError(c.anchura(), c.sAnchura(), 3),
                conError(100 * c.fraccion(), 100 * c.sFraccion(), 1), material,
                Double.isNaN(c.probabilidad()) ? "" : String.format("%.0f %%", 100 * c.probabilidad())
            });
        }

        switch (m.veredicto()) {
            case "si" -> {
                lblVeredicto.setForeground(VERDE);
                lblVeredicto.setText("✔ Se puede simular con la biblioteca: " + String.join(", ", identificados));
            }
            case "parcial" -> {
                lblVeredicto.setForeground(NARANJA);
                lblVeredicto.setText("◐ Coincidencia parcial: " + String.join(", ", identificados) + " y "
                        + sinIdentificar + " componente(s) sin identificar");
            }
            default -> {
                lblVeredicto.setForeground(ROJO);
                lblVeredicto.setText("✘ No coincide con ninguno de los " + ultimo.numMateriales() + " materiales de "
                        + VerificarEspectro.ISOTOPO + " de la biblioteca");
            }
        }
        lblDetalle.setText("<html>" + String.join("<br>", detalle(m)) + "</html>");
        botonAnadir.setEnabled(sinIdentificar > 0);
        // Que el texto y la tabla quepan: el gráfico se queda con el resto
        javax.swing.SwingUtilities.invokeLater(() -> {
            int abajo = panelResultado.getBottomComponent().getPreferredSize().height;
            int alto = panelResultado.getHeight();
            if (alto > 0) panelResultado.setDividerLocation(Math.max(alto / 3, alto - abajo - panelResultado.getDividerSize()));
        });
    }

    // Líneas de texto bajo el veredicto: ajuste, calibración, datos ajustados y avisos
    private List<String> detalle(Modelo m) {
        double[] v = ultimo.velocidades();
        var info = ultimo.info();
        List<String> lineas = new ArrayList<>();
        lineas.add(String.format("%d componente(s), χ² reducido %.2f, velocidad de %.2f a %.2f mm/s.",
                m.componentes().size(), m.chi2Reducido(), v[0], v[v.length - 1]));

        String calibracion = "Calibración: " + datos.descripcionCalibracion();
        if (info.containsKey("calibracion_no_lineal")) {
            calibracion += String.format(Locale.ROOT, ", no linealidad corregida ≤ %s mm/s, Γ del α-Fe %s mm/s",
                    info.get("calibracion_no_lineal"), info.get("calibracion_anchura"));
        }
        if (info.containsKey("plegado")) {
            String[] p = info.get("plegado").split(";");
            calibracion += ", plegado en el canal " + p[0] + ("libre".equals(p[1]) ? " (ajustado)" : "");
        }
        lineas.add(calibracion + ".");
        String[] ref = info.getOrDefault("referencia_is", "0;fija").split(";");
        if ("libre".equals(ref[1])) {
            lineas.add(String.format("Referencia del IS ajustada: %+.3f mm/s respecto al α-Fe.", m.referenciaIs()));
        }

        double vmax = Math.min(-v[0], v[v.length - 1]);
        // Campo a partir del cual las líneas 1 y 6 del sextete (±5.3123 mm/s a 33 T) quedan fuera
        double campoVisible = vmax * 33.0 / 5.3123;
        if (campoVisible < 55) {
            lineas.add(String.format("Sextetes con B &gt; %.0f T: líneas exteriores fuera del intervalo (IS y 2ε menos precisos).",
                    campoVisible));
        }
        for (String a : ultimo.avisos()) lineas.add("⚠ " + a);
        return lineas;
    }

    private static String conError(double valor, double error, int decimales) {
        if (Double.isNaN(valor)) return "";
        return String.format("%." + decimales + "f ± %." + decimales + "f", valor, error);
    }

    // Los componentes sin identificar pasan a ser un material nuevo de la biblioteca del usuario
    private void anadirABiblioteca() {
        if (ultimo == null) return;
        List<Componente> nuevos = new ArrayList<>();
        for (Componente c : modeloElegido().componentes()) {
            if (c.material() == null) nuevos.add(c);
        }
        if (nuevos.isEmpty()) return;
        String propuesto = archivo.getName().replaceFirst("\\.[^.]*$", "");
        String nombre = (String) JOptionPane.showInputDialog(this,
                "Nombre del material nuevo (" + nuevos.size() + " sitio(s): "
                        + String.join(" | ", nuevos.stream().map(Componente::huella).toList()) + "):",
                "Añadir a la biblioteca", JOptionPane.QUESTION_MESSAGE, null, null, propuesto);
        if (nombre == null) return;
        nombre = nombre.trim();
        if (nombre.isEmpty() || nombre.matches(".*[=;|#].*")) {
            JOptionPane.showMessageDialog(this, "El nombre no puede estar vacío ni contener = ; | #",
                    "Añadir a la biblioteca", JOptionPane.WARNING_MESSAGE);
            return;
        }
        try {
            String linea = VerificarEspectro.anadirHuella(nombre, nuevos);
            JOptionPane.showMessageDialog(this, "Añadido a " + VerificarEspectro.archivoUsuario() + ":\n" + linea,
                    "Añadir a la biblioteca", JOptionPane.INFORMATION_MESSAGE);
            verificar();   // ahora debería coincidir
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "No se pudo guardar: " + ex.getMessage(),
                    "Añadir a la biblioteca", JOptionPane.ERROR_MESSAGE);
        }
    }
}
