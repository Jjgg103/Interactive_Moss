package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.EditorComponentes;
import com.mycompany.interactive_moss.Python_Scripts.GraficoAjuste;
import com.mycompany.interactive_moss.Python_Scripts.GraficoSolapamiento;
import com.mycompany.interactive_moss.Python_Scripts.SpectrumPanel;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Asignacion;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Componente;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Hipotesis;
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
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;

/**
 * Una ventana del escritorio con un espectro cargado de un archivo de texto. El archivo puede
 * tener dos columnas o más (velocidad e intensidad; el resto se ignora) o una sola (cuentas por
 * canal); las líneas que no son números (cabeceras, comentarios) se ignoran.
 *
 * A la izquierda, los datos experimentales (PanelDatosExperimentales): la calibración de velocidad
 * y la fórmula química. «Calibrar» descompone el espectro y comprueba si se explica con los
 * materiales de la biblioteca (ver VerificarEspectro); si hay descomposiciones alternativas casi
 * igual de buenas, se pueden ver todas. Los materiales que podrían explicar el espectro se
 * muestran como candidatos ordenados por probabilidad, con la confianza que permiten los datos
 * conocidos. Lo que no coincide se puede añadir a la biblioteca.
 *
 * A la derecha, tras calibrar, el editor de componentes (EditorComponentes): el candidato elegido
 * refinado con Nexus, con cada componente modificable y el espectro recalculado al momento. Desde
 * el panel de la izquierda se le pueden añadir componentes nuevas.
 */
public class VentanaEspectroCargado extends JInternalFrame {
    private static final AtomicInteger contador = new AtomicInteger();
    private static final Color VERDE = new Color(0, 130, 60), NARANJA = new Color(200, 110, 0), ROJO = new Color(190, 30, 30),
            GRIS = new Color(90, 90, 90);

    private final File archivo;
    private final int numero = contador.incrementAndGet();
    private final PanelDatosExperimentales datos;

    private final JButton botonVerificar = new JButton("Calibrar (Fe57)");
    private final JButton botonAnadir = new JButton("Añadir a la biblioteca...");
    private final JButton botonRefinar = new JButton("Refinar con Nexus");
    private final JButton botonComparar = new JButton("Comparar con Nexus");
    private static final int CANDIDATOS_COMPARAR = 3;
    private List<String> argumentosUltimos = List.of();   // datos experimentales de la última verificación
    private String isotopoVerificado = "Fe57";
    private final JComboBox<String> comboModelo = new JComboBox<>();
    private final JLabel lblModelo = new JLabel("Descomposición:");
    private final JLabel lblEstado = new JLabel(" ");
    private final JLabel lblVeredicto = new JLabel();
    private final JLabel lblDetalle = new JLabel();
    private final GraficoAjuste grafico = new GraficoAjuste();
    private final EditorComponentes editor = new EditorComponentes(grafico);
    private final JScrollPane scrollEditor;
    private final JSplitPane divisionEditor;
    private final DefaultTableModel modeloTabla = new DefaultTableModel(
            new Object[] {"", "Tipo", "IS (mm/s)", "QS / 2ε (mm/s)", "B (T)", "Γ (mm/s)", "Área (%)", "Material", "Prob."}, 0) {
        @Override public boolean isCellEditable(int fila, int columna) { return false; }
        @Override public Class<?> getColumnClass(int columna) { return columna == 0 ? Icon.class : Object.class; }
    };
    private final DefaultTableModel modeloCandidatos = new DefaultTableModel(
            new Object[] {"#", "Materiales", "Prob.", "g.l.", "Escala k", "Referencia δ (mm/s)", "T (K)", "Confianza"}, 0) {
        @Override public boolean isCellEditable(int fila, int columna) { return false; }
    };
    private final JTable tablaCandidatos = new JTable(modeloCandidatos);
    private final JLabel lblCandidatos = new JLabel();
    private final JPanel panelCentro = new JPanel(new BorderLayout());
    private final JSplitPane panelResultado;
    private VerificarEspectro.Resultado ultimo;

    private VentanaEspectroCargado(File archivo, ArrayList<Double> x, ArrayList<Double> y, boolean porCanal) {
        super("Espectro cargado: " + archivo.getName(), true, true, true, true);
        this.archivo = archivo;
        this.datos = new PanelDatosExperimentales(archivo, porCanal);
        datos.alCambiarIsotopo(() -> botonVerificar.setText("Calibrar (" + datos.getIsotopo() + ")"));
        datos.alAnadirComponente(editor::anadir);
        editor.alCambiarModelo(() -> datos.habilitarAnadir(editor.tieneModelo()));
        setToolTipText(archivo.getAbsolutePath());

        SpectrumPanel panel = new SpectrumPanel(x, y);
        panel.setColorLinea(Color.BLACK);
        if (porCanal) panel.setEjeX("Canal", "%.0f");
        panelCentro.add(panel, BorderLayout.CENTER);

        botonVerificar.setToolTipText("Calibra el espectro, lo descompone en singletes, dobletes y sextetes y los "
                + "compara con las huellas de los materiales de la biblioteca");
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
        scrollTabla.setPreferredSize(new java.awt.Dimension(600, 80));
        // Candidatos: elegir uno muestra sus materiales y su escala en la tabla de componentes
        tablaCandidatos.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tablaCandidatos.getColumnModel().getColumn(0).setMaxWidth(28);
        tablaCandidatos.getColumnModel().getColumn(1).setPreferredWidth(200);
        tablaCandidatos.getSelectionModel().addListSelectionListener(e -> {
            if (!e.getValueIsAdjusting()) mostrarHipotesis();
        });
        JScrollPane scrollCandidatos = new JScrollPane(tablaCandidatos);
        scrollCandidatos.setPreferredSize(new java.awt.Dimension(600, 75));
        lblCandidatos.setFont(lblCandidatos.getFont().deriveFont(java.awt.Font.BOLD, lblCandidatos.getFont().getSize() - 1f));
        JPanel tablas = new JPanel();
        tablas.setLayout(new javax.swing.BoxLayout(tablas, javax.swing.BoxLayout.Y_AXIS));
        JLabel lblComponentes = new JLabel("Componentes");
        lblComponentes.setFont(lblCandidatos.getFont());
        for (javax.swing.JComponent c : new javax.swing.JComponent[] {lblCandidatos, scrollCandidatos, lblComponentes, scrollTabla}) {
            c.setAlignmentX(0f);
            tablas.add(c);
        }
        lblVeredicto.setFont(lblVeredicto.getFont().deriveFont(java.awt.Font.BOLD));
        JPanel cabecera = new JPanel(new BorderLayout(8, 2));
        cabecera.add(lblVeredicto, BorderLayout.NORTH);
        cabecera.add(lblDetalle, BorderLayout.CENTER);
        botonRefinar.setToolTipText("Ajusta el candidato elegido con el cálculo completo de Nexus "
                + "(saturación, forma real de las líneas) y da la fracción de hierro en cada fase");
        botonRefinar.addActionListener(e -> refinar());
        botonRefinar.setEnabled(false);
        botonComparar.setToolTipText("Refina con Nexus los " + CANDIDATOS_COMPARAR + " candidatos más probables y los ordena "
                + "por el ajuste completo (desempata lo que la aproximación rápida deja igualado)");
        botonComparar.addActionListener(e -> comparar());
        botonComparar.setEnabled(false);
        JPanel botones = new JPanel();
        botones.setLayout(new javax.swing.BoxLayout(botones, javax.swing.BoxLayout.Y_AXIS));
        botonRefinar.setAlignmentX(1f);
        botonComparar.setAlignmentX(1f);
        botonAnadir.setAlignmentX(1f);
        botones.add(botonComparar);
        botones.add(javax.swing.Box.createVerticalStrut(4));
        botones.add(botonRefinar);
        botones.add(javax.swing.Box.createVerticalStrut(4));
        botones.add(botonAnadir);
        cabecera.add(botones, BorderLayout.EAST);
        JPanel abajo = new JPanel(new BorderLayout(4, 4));
        abajo.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
        abajo.add(cabecera, BorderLayout.NORTH);
        abajo.add(tablas, BorderLayout.CENTER);
        panelResultado = new JSplitPane(JSplitPane.VERTICAL_SPLIT, grafico, abajo);
        panelResultado.setResizeWeight(0.65);

        JScrollPane scrollDatos = new JScrollPane(datos, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollDatos.setBorder(BorderFactory.createMatteBorder(0, 0, 0, 1, Color.LIGHT_GRAY));
        scrollDatos.getVerticalScrollBar().setUnitIncrement(12);
        // El editor de componentes, a la derecha: aparece tras calibrar
        scrollEditor = new JScrollPane(editor, JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED,
                JScrollPane.HORIZONTAL_SCROLLBAR_NEVER);
        scrollEditor.setBorder(BorderFactory.createMatteBorder(0, 1, 0, 0, Color.LIGHT_GRAY));
        scrollEditor.getVerticalScrollBar().setUnitIncrement(12);
        scrollEditor.setVisible(false);
        divisionEditor = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, panelCentro, scrollEditor);
        divisionEditor.setResizeWeight(1);
        JSplitPane division = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, scrollDatos, divisionEditor);
        division.setResizeWeight(0);
        division.setDividerLocation(300);

        add(barra, BorderLayout.NORTH);
        add(division, BorderLayout.CENTER);
        addInternalFrameListener(new javax.swing.event.InternalFrameAdapter() {
            @Override public void internalFrameClosed(javax.swing.event.InternalFrameEvent e) { editor.cerrar(); }
        });
    }

    // Extensiones de texto con columnas que lee cargar(); el diálogo también deja elegir "Todos los archivos"
    private static final String[] EXTENSIONES = {
        "txt", "dat", "csv", "tsv", "asc", "prn", "xy", "out", "mos", "moss", "exp"
    };

    /** Filtro de los diálogos que abren espectros. */
    public static FileNameExtensionFilter filtroEspectros() {
        return new FileNameExtensionFilter("Espectros (*." + String.join(", *.", EXTENSIONES) + ")", EXTENSIONES);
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
        botonRefinar.setEnabled(false);
        botonComparar.setEnabled(false);
        argumentosUltimos = argumentos;
        isotopoVerificado = datos.getIsotopo();
        lblEstado.setText("Calibrando...");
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
                    VerificarEspectro.Resultado r = get();
                    Modelo mejor = r.mejor();
                    // El editor arranca con el candidato que se muestra primero (la mejor descomposición)
                    editor.iniciar(archivo, argumentos, isotopoVerificado, 1, mejor.hipotesis().isEmpty() ? 0 : 1);
                    mostrar(r);
                    mostrarEditor();
                } catch (ExecutionException ex) {
                    JOptionPane.showMessageDialog(VentanaEspectroCargado.this,
                            "No se pudo calibrar el espectro:\n" + ex.getCause().getMessage(),
                            "Calibrar", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }
        }.execute();
    }

    // El panel del editor, la primera vez que se calibra
    private void mostrarEditor() {
        if (scrollEditor.isVisible()) return;
        scrollEditor.setVisible(true);
        int ancho = editor.getPreferredSize().width + scrollEditor.getVerticalScrollBar().getPreferredSize().width + 4;
        divisionEditor.setDividerLocation(Math.max(200, divisionEditor.getWidth() - ancho - divisionEditor.getDividerSize()));
        divisionEditor.revalidate();
    }

    private void mostrar(VerificarEspectro.Resultado r) {
        ultimo = r;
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

    // La hipótesis elegida en la tabla de candidatos, o null si no hay ninguna
    private Hipotesis hipotesisElegida() {
        List<Hipotesis> hs = modeloElegido().hipotesis();
        if (hs.isEmpty()) return null;
        int fila = tablaCandidatos.getSelectedRow();
        return hs.get(fila < 0 || fila >= hs.size() ? 0 : fila);
    }

    private void mostrarModelo() {
        if (ultimo == null) return;
        Modelo m = modeloElegido();
        modeloCandidatos.setRowCount(0);
        for (int h = 0; h < m.hipotesis().size(); h++) {
            Hipotesis hip = m.hipotesis().get(h);
            modeloCandidatos.addRow(new Object[] {
                h + 1, String.join(" + ", hip.materiales()),
                Double.isNaN(hip.probabilidad()) ? "—" : String.format("%.0f %%", 100 * hip.probabilidad()),
                hip.gradosLibertad(),
                ultimo.escalaConocida() ? "conocida" : conError(hip.escala(), hip.sEscala(), 4),
                Double.isNaN(ultimo.referenciaConocida()) ? conError(hip.referencia(), hip.sReferencia(), 3) : "conocida",
                ultimo.temperaturaConocida() ? "conocida" : String.format("%.0f", hip.temperatura()),
                hip.confianza()
            });
        }
        lblCandidatos.setText(m.hipotesis().isEmpty() ? "Candidatos: ninguno de la biblioteca encaja"
                : "Candidatos (elija uno para ver su asignación)");
        if (!m.hipotesis().isEmpty()) tablaCandidatos.setRowSelectionInterval(0, 0);
        mostrarHipotesis();
    }

    private void mostrarHipotesis() {
        if (ultimo == null) return;
        Modelo m = modeloElegido();
        Hipotesis hip = hipotesisElegida();
        // Escala y referencia con las que mostrar los valores: los de la hipótesis o los conocidos
        double k = hip != null ? hip.escala() : ultimo.escalaConocida() ? 1.0 : Double.NaN;
        double delta = hip != null ? hip.referencia() : ultimo.referenciaConocida();
        // Mientras el editor refina con Nexus otro candidato, el ajuste rápido de la verificación
        int numeroModelo = Math.max(0, comboModelo.getSelectedIndex()) + 1;
        int numeroHipotesis = hip == null ? 0 : m.hipotesis().indexOf(hip) + 1;
        if (editor.seleccionar(numeroModelo, numeroHipotesis) || !editor.tieneModelo()) grafico.setModelo(ultimo.velocidades(), m, k);
        double conocida = ultimo.referenciaConocida();
        datos.mostrarReferencia(!Double.isNaN(conocida) ? String.format("Usada: δ = %+.3f mm/s.", conocida)
                : hip != null ? "Libre: el candidato elegido la ajusta a δ = " + conError(hip.referencia(), hip.sReferencia(), 3) + " mm/s."
                : "Libre: ningún candidato la fijó.");

        modeloTabla.setRowCount(0);
        List<Componente> comps = m.componentes();
        int sinIdentificar = 0;
        for (int i = 0; i < comps.size(); i++) {
            Componente c = comps.get(i).enEscala(Double.isNaN(k) ? 1.0 : k, Double.isNaN(delta) ? 0.0 : delta);
            Asignacion a = hip == null ? null : hip.asignaciones().get(i);
            String material;
            if (a != null) {
                long sitios = hip.asignaciones().values().stream().filter(o -> o.material().equals(a.material())).count();
                material = a.material() + (sitios > 1 ? " (sitio " + a.sitio() + ")" : "");
            } else {
                sinIdentificar++;
                material = "— sin identificar —";
            }
            modeloTabla.addRow(new Object[] {
                GraficoSolapamiento.icono(GraficoAjuste.colorComponente(i), 12), c.descripcion(),
                conError(c.isomerShift(), c.sIsomerShift(), 3), conError(c.qs(), c.sQs(), 3),
                conError(c.campo(), c.sCampo(), 2), conError(c.anchura(), c.sAnchura(), 3),
                conError(100 * c.fraccion(), 100 * c.sFraccion(), 1), material,
                a == null ? "" : String.format("%.0f %%", 100 * a.probabilidad())
            });
        }

        String materiales = hip == null ? "" : String.join(", ", hip.materiales());
        String veredicto = hip == null ? "no" : hip.veredicto();
        String confianza = hip == null ? "" : " (confianza " + hip.confianza() + ")";
        switch (veredicto) {
            case "si" -> {
                lblVeredicto.setForeground(VERDE);
                lblVeredicto.setText("alta".equals(hip.confianza()) ? "✔ Se puede simular con la biblioteca: " + materiales
                        : "✔ Compatible con: " + materiales + confianza);
            }
            case "parcial" -> {
                lblVeredicto.setForeground(NARANJA);
                lblVeredicto.setText("◐ Coincidencia parcial: " + materiales + " y " + sinIdentificar
                        + " componente(s) sin identificar" + confianza);
            }
            case "indeterminado" -> {
                lblVeredicto.setForeground(GRIS);
                lblVeredicto.setText("? Compatible con " + materiales + ", pero sin datos para confirmarlo "
                        + "(lo que se ajustó consume toda la información del espectro)");
            }
            default -> {
                lblVeredicto.setForeground(ROJO);
                lblVeredicto.setText("✘ No coincide con ninguno de los " + ultimo.numMateriales() + " materiales de "
                        + isotopoVerificado + " de la biblioteca"
                        + (ultimo.descartados() > 0 ? " (" + ultimo.descartados() + " descartados por la fórmula)" : ""));
            }
        }
        List<String> lineas = detalle(m, hip);
        if (Double.isNaN(k)) {
            lineas.add(0, "⚠ Escala de velocidad desconocida y sin candidatos que la fijen: IS, QS, B y Γ están en "
                    + "unidades medidas, no en mm/s ni T.");
        }
        lblDetalle.setText("<html>" + String.join("<br>", lineas) + "</html>");
        String motivo = motivoSinEscala(hip);
        botonAnadir.setEnabled(sinIdentificar > 0 && motivo == null);
        botonRefinar.setEnabled(motivo == null && !m.componentes().isEmpty());
        botonComparar.setEnabled(m.hipotesis().size() > 1);
        botonComparar.setToolTipText(m.hipotesis().size() > 1
                ? "Refina con Nexus los " + Math.min(CANDIDATOS_COMPARAR, m.hipotesis().size()) + " candidatos más "
                + "probables y los ordena por el ajuste completo"
                : "No disponible: hace falta más de un candidato");
        botonRefinar.setToolTipText(motivo != null ? "No disponible: " + motivo
                : "Ajusta " + (hip != null ? "el candidato elegido" : "los componentes") + " con el cálculo completo de "
                + "Nexus (saturación, forma real de las líneas) y da la fracción de hierro en cada fase");
        botonAnadir.setToolTipText(motivo != null ? "No disponible: " + motivo
                : "Guarda los componentes sin identificar como un material nuevo de la biblioteca");
        // Que el texto y las tablas quepan: el gráfico se queda con el resto
        javax.swing.SwingUtilities.invokeLater(() -> {
            int abajo = panelResultado.getBottomComponent().getPreferredSize().height;
            int alto = panelResultado.getHeight();
            if (alto > 0) panelResultado.setDividerLocation(Math.max(alto / 3, alto - abajo - panelResultado.getDividerSize()));
        });
    }

    // Líneas de texto bajo el veredicto: ajuste, calibración, datos ajustados y avisos
    private List<String> detalle(Modelo m, Hipotesis hip) {
        double[] v = ultimo.velocidades();
        var info = ultimo.info();
        List<String> lineas = new ArrayList<>();
        lineas.add(String.format("%d componente(s), χ² reducido %.2f, velocidad medida de %.2f a %.2f.",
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
        if (!datos.getFormula().isEmpty()) {
            lineas.add("Fórmula de la muestra: " + datos.getFormula() + " (" + ultimo.descartados()
                    + " material(es) descartado(s)).");
        }

        // Varias hipótesis casi igual de probables: los datos no permiten elegir
        List<Hipotesis> hs = m.hipotesis();
        if (hs.size() > 1 && !Double.isNaN(hs.get(0).probabilidad()) && !Double.isNaN(hs.get(1).probabilidad())
                && hs.get(1).asignaciones().size() == hs.get(0).asignaciones().size()
                && hs.get(1).probabilidad() >= 0.5 * hs.get(0).probabilidad()) {
            lineas.add("⚠ Varios candidatos son casi igual de probables: los datos conocidos no permiten elegir entre ellos.");
        }

        double k = hip != null ? hip.escala() : 1.0;
        double vmax = k * Math.min(-v[0], v[v.length - 1]);
        // Campo a partir del cual las líneas exteriores del sextete quedan fuera del intervalo
        // (velocidad por tesla de esas líneas: 5.3123/33 mm/s en ⁵⁷Fe)
        double exterior = Double.parseDouble(info.getOrDefault("linea_exterior", String.valueOf(5.3123 / 33)));
        double campoVisible = vmax / exterior;
        if (campoVisible < 55 && (ultimo.escalaConocida() || hip != null)) {
            lineas.add(String.format("Sextetes con B &gt; %.0f T: líneas exteriores fuera del intervalo (IS y 2ε menos precisos).",
                    campoVisible));
        }
        for (String a : ultimo.avisos()) lineas.add("⚠ " + a);
        return lineas;
    }

    // Comparación con Nexus de los mejores candidatos, en otra ventana del escritorio
    private void comparar() {
        if (ultimo == null) return;
        int modelo = Math.max(0, comboModelo.getSelectedIndex()) + 1;
        ejecutarNexus("Comparando con Nexus...", () -> new VentanaRefinamiento(archivo.getName(),
                VerificarEspectro.comparar(archivo, argumentosUltimos, modelo, CANDIDATOS_COMPARAR, "Comparacion_" + numero)));
    }

    /** Lo que calcula el motor con Nexus y la ventana que muestra el resultado. */
    private interface TareaNexus {
        VentanaRefinamiento ejecutar() throws Exception;
    }

    // Ejecuta la tarea fuera del EDT con los botones desactivados y abre su ventana en el escritorio
    private void ejecutarNexus(String estado, TareaNexus tarea) {
        botonRefinar.setEnabled(false);
        botonComparar.setEnabled(false);
        botonVerificar.setEnabled(false);
        lblEstado.setText(estado);
        new SwingWorker<VentanaRefinamiento, Void>() {
            @Override
            protected VentanaRefinamiento doInBackground() throws Exception {
                return tarea.ejecutar();
            }

            @Override
            protected void done() {
                botonVerificar.setEnabled(true);
                lblEstado.setText(" ");
                mostrarHipotesis();   // vuelve a activar los botones según el candidato elegido
                try {
                    VentanaRefinamiento v = get();
                    javax.swing.JDesktopPane escritorio = getDesktopPane();
                    if (escritorio != null) {
                        int w = (int) (escritorio.getWidth() * 0.75), h = (int) (escritorio.getHeight() * 0.85);
                        v.setBounds(getX() + 30, getY() + 30, Math.max(w, 500), Math.max(h, 400));
                        escritorio.add(v);
                        v.setVisible(true);
                        v.setSelected(true);
                    }
                } catch (ExecutionException ex) {
                    JOptionPane.showMessageDialog(VentanaEspectroCargado.this,
                            "No se pudo calcular con Nexus:\n" + ex.getCause().getMessage(), "Nexus", JOptionPane.ERROR_MESSAGE);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                } catch (java.beans.PropertyVetoException ex) {
                    // la ventana no quiso activarse: se deja como está
                }
            }
        }.execute();
    }

    // Refinamiento con Nexus del candidato elegido, en otra ventana del escritorio
    private void refinar() {
        if (ultimo == null) return;
        int modelo = Math.max(0, comboModelo.getSelectedIndex()) + 1;
        Hipotesis hip = hipotesisElegida();
        int hipotesis = hip == null ? 0 : modeloElegido().hipotesis().indexOf(hip) + 1;
        String titulo = archivo.getName() + (hip == null ? " (sin candidato)" : " — " + String.join(" + ", hip.materiales()));
        ejecutarNexus("Refinando con Nexus...", () -> new VentanaRefinamiento(titulo,
                VerificarEspectro.refinar(archivo, argumentosUltimos, modelo, hipotesis, "Refinamiento_" + numero)));
    }

    /**
     * Por qué no se puede guardar una huella con la hipótesis elegida (null si se puede): la
     * escala o la referencia no se conocen y ningún material confirmado de la biblioteca las fijó,
     * así que la huella quedaría en unas unidades desconocidas.
     */
    private String motivoSinEscala(Hipotesis hip) {
        boolean fijadaPorHipotesis = hip != null && hip.gradosLibertad() > 0;
        if (!ultimo.escalaConocida() && !fijadaPorHipotesis) {
            return "la escala de velocidad no se conoce y ningún material de la biblioteca permitió fijarla. "
                    + "Calibre el espectro (α-Fe o .cal) o indique la velocidad máxima exacta.";
        }
        if (Double.isNaN(ultimo.referenciaConocida()) && !fijadaPorHipotesis) {
            return "la referencia del IS no se conoce y ningún material de la biblioteca permitió fijarla. "
                    + "Indique la fuente o la referencia.";
        }
        return null;
    }

    private static String conError(double valor, double error, int decimales) {
        if (Double.isNaN(valor)) return "";
        return String.format("%." + decimales + "f ± %." + decimales + "f", valor, error);
    }

    // Los componentes sin identificar pasan a ser un material nuevo de la biblioteca del usuario,
    // en la escala real: la conocida o la que fijó la hipótesis elegida
    private void anadirABiblioteca() {
        if (ultimo == null) return;
        Hipotesis hip = hipotesisElegida();
        String motivo = motivoSinEscala(hip);
        if (motivo != null) {
            JOptionPane.showMessageDialog(this, "No se puede añadir a la biblioteca: " + motivo,
                    "Añadir a la biblioteca", JOptionPane.WARNING_MESSAGE);
            return;
        }
        double k = hip != null ? hip.escala() : 1.0;
        double delta = hip != null ? hip.referencia() : ultimo.referenciaConocida();
        List<Componente> nuevos = new ArrayList<>();
        List<Componente> comps = modeloElegido().componentes();
        for (int i = 0; i < comps.size(); i++) {
            if (hip == null || !hip.asignaciones().containsKey(i)) nuevos.add(comps.get(i).enEscala(k, delta));
        }
        if (nuevos.isEmpty()) return;

        JTextField txtNombre = new JTextField(archivo.getName().replaceFirst("\\.[^.]*$", ""), 20);
        JTextField txtFormula = new JTextField(datos.getFormula(), 20);
        JTextField txtDensidad = new JTextField(8);
        JPanel dialogo = new JPanel(new java.awt.GridLayout(0, 1, 2, 2));
        dialogo.add(new JLabel(nuevos.size() + " sitio(s): " + String.join(" | ", nuevos.stream().map(Componente::huella).toList())));
        dialogo.add(new JLabel("Nombre del material nuevo:"));
        dialogo.add(txtNombre);
        dialogo.add(new JLabel("Fórmula química (opcional, para descartarlo por elementos):"));
        dialogo.add(txtFormula);
        dialogo.add(new JLabel("Densidad en g/cm³ (opcional, para refinarlo con Nexus):"));
        dialogo.add(txtDensidad);
        if (JOptionPane.showConfirmDialog(this, dialogo, "Añadir a la biblioteca", JOptionPane.OK_CANCEL_OPTION,
                JOptionPane.QUESTION_MESSAGE) != JOptionPane.OK_OPTION) return;
        String nombre = txtNombre.getText().trim(), formula = txtFormula.getText().trim();
        if (nombre.isEmpty() || nombre.matches(".*[=;|#+].*") || formula.matches(".*[=;|#].*")) {
            JOptionPane.showMessageDialog(this, "El nombre no puede estar vacío ni contener = ; | # +, ni la fórmula = ; | #",
                    "Añadir a la biblioteca", JOptionPane.WARNING_MESSAGE);
            return;
        }
        double densidad = Double.NaN;
        if (!txtDensidad.getText().isBlank()) {
            try {
                densidad = Double.parseDouble(txtDensidad.getText().trim().replace(',', '.'));
            } catch (NumberFormatException e) {
                densidad = -1;
            }
            if (!(densidad > 0)) {
                JOptionPane.showMessageDialog(this, "La densidad debe ser un número positivo (g/cm³).",
                        "Añadir a la biblioteca", JOptionPane.WARNING_MESSAGE);
                return;
            }
        }
        // La temperatura de la medida: la conocida o la que fijó la hipótesis
        double temperatura = ultimo.temperaturaConocida()
                ? Double.parseDouble(ultimo.info().getOrDefault("temperatura", "295;fija").split(";")[0])
                : hip != null && hip.gradosLibertad() > 0 ? hip.temperatura() : Double.NaN;
        try {
            String linea = VerificarEspectro.anadirHuella(nombre, isotopoVerificado, nuevos, formula, temperatura, densidad);
            JOptionPane.showMessageDialog(this, "Añadido a " + VerificarEspectro.archivoUsuario() + ":\n" + linea,
                    "Añadir a la biblioteca", JOptionPane.INFORMATION_MESSAGE);
            verificar();   // ahora debería coincidir
        } catch (IOException ex) {
            JOptionPane.showMessageDialog(this, "No se pudo guardar: " + ex.getMessage(),
                    "Añadir a la biblioteca", JOptionPane.ERROR_MESSAGE);
        }
    }
}
