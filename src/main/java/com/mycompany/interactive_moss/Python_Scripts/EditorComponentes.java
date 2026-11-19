package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.DoubleConsumer;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.ButtonGroup;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JSlider;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

/**
 * Editor de las componentes de un espectro calibrado, como en Recoil, pero con el efecto de cada
 * cambio a la vista al momento, como en la ventana interactiva: el espectro se recalcula con Nexus
 * (MotorEditor, un proceso que se queda abierto) cada vez que se mueve un control.
 *
 * Parte del candidato elegido refinado con Nexus. Se elige una componente y se modifica:
 * - «Mod Nexus»: los parámetros de Nexus en bruto (campo, ángulo, isotropía, Lamb-Mössbauer).
 * - «Mod Physic»: los controles físicos, como en ControlesFisicos: la temperatura y el campo
 *   externo (de la medida: valen para todas las componentes), las propiedades del cristal y las
 *   áreas de los picos. El IS, el campo y el factor f salen de ellos; al entrar en este modo se
 *   eligen de forma que el espectro no cambie (θ Debye que da el f actual, campo de saturación
 *   que da el campo actual).
 * - «Mod Simple»: los controles de Recoil sobre los parámetros de Nexus: campo H, razón de áreas
 *   (A2/A3 o A+/A−), acoplamientos δ₁ (IS) y ε₁ (ε) al parámetro distribuido, y restricciones que
 *   ligan un parámetro de una componente al de otra (k·valor + c). Las restricciones valen en los
 *   tres modos (los parámetros ligados quedan desactivados), pero solo se editan aquí.
 * IS, QS, η, ensanchamiento, distribución y espesor son comunes a los tres modos. Los parámetros
 * marcados como «libre» se pueden ajustar con Nexus desde los valores puestos a mano.
 *
 * Se pueden añadir componentes que no estaban en el ajuste (anadir, desde el panel de datos
 * experimentales): cada una va en una fase propia de material genérico y se edita como las demás.
 */
public class EditorComponentes extends JPanel {
    private static final int IS = 0, QS = 1, CAMPO = 2, THETA = 3, BETA = 4, ISO = 5, ETA = 6, ENS = 7, SIGMA = 8,
            ESPESOR = 9, F = 10, D1 = 11, E1 = 12;
    // Los que se pueden ligar entre componentes (Mod Simple), con su nombre
    private static final String[][] LIGABLES = {{"is", "IS"}, {"qs", "QS / ε"}, {"campo", "Campo H"}, {"eta", "η"},
            {"ens", "Ensanch."}, {"sigma", "σ distrib."}, {"d1", "δ₁"}, {"e1", "ε₁"}};
    private static final String[] SPINS = {"0", "1/2", "1", "3/2", "2", "5/2", "3", "7/2"};
    // Un sextete de un material sin datos magnéticos: Fe³⁺ de alto spin con una temperatura de orden supuesta
    private static final String SPIN_SUPUESTO = "5/2";
    private static final double ORDEN_SUPUESTO = 950.0;
    private static final int ANCHO = 390;

    /** Una componente en el editor: sus valores de Nexus y su estado en los controles físicos. */
    private static final class Comp {
        final String tipo;
        final int fase;
        final double[] v;
        double is0, debye = 300, temperaturaOrden, campoSaturacion, razonSextete = 2, razonDoblete = 1;
        String spin = "0";
        boolean antiferro, polvo = true, supuesto;
        final Set<String> libres = new LinkedHashSet<>();

        Comp(MotorEditor.Componente c) {
            tipo = c.tipo();
            fase = c.fase();
            v = c.valores().clone();
        }

        String base() { return tipo.replace("_dist", ""); }

        /** Forma actual según los valores, que puede no ser la del ajuste: con campo, sextete; con QS, doblete. */
        String forma() {
            return v[CAMPO] > 0.05 ? "sextete" : Math.abs(v[QS]) > 0.005 ? "doblete" : "singlete";
        }

        /**
         * El gradiente va con el campo (θ = β, y el QS de Nexus es 2ε) si hay campo, salvo en los
         * dobletes del ajuste, cuyo gradiente es del cristal (su β sale de A+/A−).
         */
        boolean gradienteConCampo() {
            return v[CAMPO] > 0.05 && !base().equals("doblete");
        }
    }

    private record Peticion(int generacion, List<double[]> valores) {}

    private final GraficoAjuste grafico;
    private final ExecutorService hilo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "editor-componentes");
        t.setDaemon(true);
        return t;
    });
    private final AtomicReference<Peticion> pendiente = new AtomicReference<>();
    private volatile MotorEditor motor;      // solo se usa desde el hilo del editor
    private volatile int generacion;         // cambia con cada modelo cargado: descarta cálculos viejos
    private String claveCargada;             // "modelo;hipótesis" pedido por última vez

    // Datos para los controles físicos (archivos de "moss_engine listar" y la tabla magnética)
    private final Map<String, double[]> datosIsotopos = new HashMap<>();
    private final Map<String, String[]> magnetismo = new HashMap<>();
    private double[] isotopo;   // energía (eV) y masa (u) del isótopo, o null

    private MotorEditor.Estado inicial, estado;
    private final List<Comp> comps = new ArrayList<>();
    private int seleccion, originales;   // originales: las del refinamiento; las de después, añadidas
    private boolean modoFisico, modoSimple, cargando, cambiandoComponentes;
    private List<MotorEditor.Regla> reglas = new ArrayList<>();
    private final List<Runnable> alCambiarModelo = new ArrayList<>();
    private double temperatura, temperaturaRef, campoExterno, anguloCampo;

    // ---- Controles
    private final JLabel lblEstado = new JLabel(" ");
    private final JPanel contenido = new JPanel();
    private final JComboBox<String> comboComp = new JComboBox<>();
    private final JLabel lblFase = new JLabel();
    private final JLabel lblForma = new JLabel(" ");
    private final JButton botonQuitar = new JButton("Quitar componente");
    private final JRadioButton radioNexus = new JRadioButton("Mod Nexus", true);
    private final JRadioButton radioFisico = new JRadioButton("Mod Physic");
    private final JRadioButton radioSimple = new JRadioButton("Mod Simple");
    private final Fila filaIs = new Fila("IS", "mm/s", "%.3f", "is");
    private final Fila filaQs = new Fila("QS", "mm/s", "%.3f", "qs");
    private final Fila filaEta = new Fila("Asimetría η", "", "%.2f", "eta");
    private final Fila filaEns = new Fila("Ensanch.", "×Γ₀", "%.2f", "ens");
    private final Fila filaSigma = new Fila("σ distrib.", "", "%.3f", "sigma");
    private final Fila filaEspesor = new Fila("Espesor", "nm", "%.0f", "espesor");
    // Mod Nexus
    private final JPanel panelNexus = bloque("Parámetros de Nexus");
    private final Fila filaCampo = new Fila("Campo B", "T", "%.2f", "campo");
    private final Fila filaTheta = new Fila("Campo θ", "°", "%.1f", null);
    private final Fila filaBeta = new Fila("EFG β", "°", "%.1f", null);
    private final JCheckBox checkIso = new JCheckBox("Isotrópico (polvo)");
    private final Fila filaF = new Fila("f (Lamb-M.)", "", "%.3f", null);
    // Mod Physic
    private final JPanel panelFisico = bloque("Controles físicos");
    private final Fila filaTemperatura = new Fila("Temperatura", "K", "%.0f", null);
    private final Fila filaCampoExt = new Fila("B externo", "T", "%.2f", null);
    private final Fila filaAnguloCampo = new Fila("θ B externo", "°", "%.1f", null);
    private final Fila filaDebye = new Fila("θ Debye", "K", "%.0f", null);
    private final JComboBox<String> comboSpin = new JComboBox<>(SPINS);
    private final JComboBox<String> comboOrden = new JComboBox<>(new String[] {"Ferro/ferri", "Antiferro"});
    private final Fila filaOrden = new Fila("T orden", "K", "%.0f", null);
    private final Fila filaSaturacion = new Fila("B hf a 0 K", "T", "%.2f", null);
    private final JCheckBox checkPolvo = new JCheckBox("Polvo (orientaciones al azar)");
    private final Fila filaA23 = new Fila("A2/A3", "", "%.2f", null);
    private final Fila filaAdoblete = new Fila("A+/A−", "", "%.2f", null);
    private final JLabel lblFisica = new JLabel();
    private final JLabel lblSupuesto = new JLabel();
    // Mod Simple
    private final JPanel panelSimple = bloque("Como en Recoil");
    private final Fila filaCampoS = new Fila("Campo H", "T", "%.2f", "campo");
    private final JCheckBox checkPolvoS = new JCheckBox("Polvo (orientaciones al azar)");
    private final Fila filaRazonS = new Fila("A2/A3", "", "%.2f", null);
    private final Fila filaD1 = new Fila("δ₁", "", "%.4f", "d1");
    private final Fila filaE1 = new Fila("ε₁ (mm/s/T)", "", "%.4f", "e1");
    private final JPanel panelReglas = bloque("Restricciones entre componentes");
    private final JPanel listaReglas = new JPanel();
    private final JComboBox<String> comboParam = new JComboBox<>();
    private final JComboBox<String> comboRef = new JComboBox<>();
    private final List<String> clavesParam = new ArrayList<>();
    private final List<Integer> indicesRef = new ArrayList<>();
    private final JTextField txtK = new JTextField("1", 4);
    private final JTextField txtC = new JTextField("0", 4);
    private final JButton botonLigar = new JButton("Ligar");
    private String formaRazon = "";
    // Ajuste
    private final JButton botonAjustar = new JButton("Ajustar libres");
    private final JButton botonRestaurar = new JButton("Restaurar");
    private final JLabel lblAjuste = new JLabel(" ");

    public EditorComponentes(GraficoAjuste grafico) {
        super(new BorderLayout());
        this.grafico = grafico;
        cargarDatos();
        setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));

        JLabel titulo = new JLabel("Componentes");
        titulo.setFont(titulo.getFont().deriveFont(Font.BOLD));
        JPanel cabecera = new JPanel();
        cabecera.setLayout(new BoxLayout(cabecera, BoxLayout.Y_AXIS));
        izquierda(cabecera, titulo);
        izquierda(cabecera, lblEstado);
        add(cabecera, BorderLayout.NORTH);

        contenido.setLayout(new BoxLayout(contenido, BoxLayout.Y_AXIS));
        comboComp.setRenderer(new DefaultListCellRenderer() {
            @Override
            public Component getListCellRendererComponent(JList<?> lista, Object valor, int indice, boolean elegido, boolean foco) {
                JLabel l = (JLabel) super.getListCellRendererComponent(lista, valor, indice, elegido, foco);
                int i = indice >= 0 ? indice : comboComp.getSelectedIndex();
                if (i >= 0) l.setIcon(GraficoSolapamiento.icono(GraficoAjuste.colorComponente(i), 12));
                return l;
            }
        });
        comboComp.addActionListener(e -> {
            if (!cargando && comboComp.getSelectedIndex() >= 0) {
                seleccion = comboComp.getSelectedIndex();
                mostrarComponente();
                grafico.setResaltado(seleccion);
            }
        });
        izquierda(contenido, comboComp);
        izquierda(contenido, lblFase);
        izquierda(contenido, lblForma);
        botonQuitar.setToolTipText("Quita del espectro esta componente añadida");
        botonQuitar.addActionListener(e -> quitar());
        izquierda(contenido, botonQuitar);
        ButtonGroup modos = new ButtonGroup();
        modos.add(radioNexus);
        modos.add(radioFisico);
        modos.add(radioSimple);
        radioNexus.setToolTipText("Modifica los parámetros de Nexus en bruto");
        radioFisico.setToolTipText("Modifica la componente con la temperatura, el campo externo, el cristal y las áreas de los picos");
        radioSimple.setToolTipText("Controles como los de Recoil: áreas de los picos, acoplamientos δ₁ y ε₁ y restricciones entre componentes");
        radioNexus.addActionListener(e -> cambiarModo(false, false));
        radioFisico.addActionListener(e -> cambiarModo(true, false));
        radioSimple.addActionListener(e -> cambiarModo(false, true));
        JPanel filaModos = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 0));
        filaModos.add(radioNexus);
        filaModos.add(radioFisico);
        filaModos.add(radioSimple);
        izquierda(contenido, filaModos);

        JPanel comunes = bloque("Parámetros hiperfinos");
        for (Fila f : new Fila[] {filaIs, filaQs, filaEta, filaEns, filaSigma, filaEspesor}) comunes.add(f.panel);
        filaEns.setAyuda("Anchura de las líneas en múltiplos de la natural (broadening de Nexus)");
        filaEspesor.setAyuda("Espesor de la capa de la fase (nm): lo comparten todas sus componentes");
        izquierda(contenido, comunes);

        for (Fila f : new Fila[] {filaCampo, filaTheta, filaBeta}) panelNexus.add(f.panel);
        filaTheta.setAyuda("Ángulo del campo hiperfino con el haz (el gradiente, paralelo a él); solo sin «Isotrópico»");
        filaBeta.setAyuda("Ángulo del eje principal del gradiente de campo eléctrico con el haz; solo sin «Isotrópico»");
        izquierda(panelNexus, checkIso);
        panelNexus.add(filaF.panel);
        filaF.setAyuda("Factor de Lamb-Mössbauer de la fase");
        izquierda(contenido, panelNexus);

        JLabel medida = new JLabel("<html><small>De la medida (todas las componentes):</small></html>");
        izquierda(panelFisico, medida);
        for (Fila f : new Fila[] {filaTemperatura, filaCampoExt, filaAnguloCampo}) panelFisico.add(f.panel);
        izquierda(panelFisico, new JLabel("<html><small>Del cristal de esta componente:</small></html>"));
        panelFisico.add(filaDebye.panel);
        JPanel magnetico = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        magnetico.add(new JLabel("Spin"));
        magnetico.add(comboSpin);
        magnetico.add(comboOrden);
        izquierda(panelFisico, magnetico);
        panelFisico.add(filaOrden.panel);
        panelFisico.add(filaSaturacion.panel);
        izquierda(panelFisico, lblSupuesto);
        izquierda(panelFisico, checkPolvo);
        panelFisico.add(filaA23.panel);
        panelFisico.add(filaAdoblete.panel);
        izquierda(panelFisico, lblFisica);
        filaDebye.setAyuda("Temperatura de Debye de la fase: da el factor f y el Doppler de segundo orden");
        filaSaturacion.setAyuda("Campo hiperfino de saturación: el campo interno es este por la imanación de Brillouin");
        filaA23.setAyuda("Razón entre las áreas de las líneas 2 y 3 del sextete (3 : x : 1)");
        filaAdoblete.setAyuda("Razón entre las áreas de la línea de mayor y de menor velocidad del doblete");
        panelFisico.setVisible(false);
        izquierda(contenido, panelFisico);

        panelSimple.add(filaCampoS.panel);
        izquierda(panelSimple, checkPolvoS);
        for (Fila f : new Fila[] {filaRazonS, filaD1, filaE1}) panelSimple.add(f.panel);
        filaCampoS.setAyuda("Campo hiperfino (T)");
        filaD1.setAyuda("Acoplamiento del IS al parámetro distribuido: IS = IS medio + δ₁·(QS − QS medio), "
                + "o + δ₁·(H − H medio) con distribución de campo");
        filaE1.setAyuda("Acoplamiento de ε al campo distribuido: ε = ε medio + ε₁·(H − H medio)");
        checkPolvoS.setToolTipText("Orientaciones al azar: A2/A3 = 2 en el sextete y A+/A− = 1 en el doblete");
        panelSimple.setVisible(false);
        izquierda(contenido, panelSimple);

        // Sin izquierda(): su altura cambia con las reglas (izquierda la fijaría a la de la lista vacía)
        listaReglas.setLayout(new BoxLayout(listaReglas, BoxLayout.Y_AXIS));
        listaReglas.setAlignmentX(0f);
        panelReglas.add(listaReglas);
        JPanel nueva1 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        nueva1.add(new JLabel("Ligar"));
        nueva1.add(comboParam);
        nueva1.add(new JLabel("al de"));
        nueva1.add(comboRef);
        izquierda(panelReglas, nueva1);
        JPanel nueva2 = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
        nueva2.add(new JLabel("× k"));
        nueva2.add(txtK);
        nueva2.add(new JLabel("+ c"));
        nueva2.add(txtC);
        nueva2.add(botonLigar);
        izquierda(panelReglas, nueva2);
        comboParam.setToolTipText("Parámetro de esta componente que pasa a depender del de otra");
        comboRef.setToolTipText("Componente de referencia: su parámetro manda (y es el que se ajusta)");
        txtK.setToolTipText("Valor ligado = k × valor de la referencia + c");
        txtC.setToolTipText("Valor ligado = k × valor de la referencia + c");
        botonLigar.setToolTipText("Liga el parámetro: deja de poder moverse y ajustarse por sí solo");
        comboParam.addActionListener(e -> {
            if (!cargando) rellenarReferencias();
        });
        botonLigar.addActionListener(e -> ligar());
        panelReglas.setVisible(false);
        izquierda(contenido, panelReglas);

        botonAjustar.setToolTipText("Ajusta con Nexus los parámetros marcados como «libre» (de todas las componentes), "
                + "desde los valores actuales; el resto queda fijo");
        botonRestaurar.setToolTipText("Vuelve al candidato refinado con Nexus (sin las componentes añadidas)");
        botonAjustar.addActionListener(e -> ajustar());
        botonRestaurar.addActionListener(e -> restaurar());
        JPanel botones = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 4));
        botones.add(botonAjustar);
        botones.add(botonRestaurar);
        izquierda(contenido, botones);
        izquierda(contenido, lblAjuste);
        contenido.add(Box.createVerticalGlue());
        contenido.setVisible(false);
        add(contenido, BorderLayout.CENTER);

        conectarControles();
    }

    // Ancho fijo (va en un panel con barra vertical); el alto, el del contenido
    @Override
    public Dimension getPreferredSize() {
        return new Dimension(ANCHO, super.getPreferredSize().height);
    }

    // ------------------------------------------------------------ Motor

    /**
     * Arranca el motor con un espectro recién calibrado (cierra el anterior) y carga el candidato
     * hipotesis (desde 1; 0 = ninguno) de la descomposición modelo (desde 1).
     */
    public void iniciar(File archivo, List<String> datosExperimentales, String nombreIsotopo, int modelo, int hipotesis) {
        isotopo = datosIsotopos.get(nombreIsotopo);
        int g = ++generacion;
        claveCargada = modelo + ";" + hipotesis;
        esperar("Arrancando el motor de Nexus...");
        hilo.execute(() -> {
            try {
                if (motor != null) motor.close();
                motor = null;
                motor = MotorEditor.iniciar(archivo, datosExperimentales);
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> fallo(g, e));
                return;
            }
            cargarEnHilo(g, modelo, hipotesis);
        });
    }

    /**
     * Carga otro candidato (o descomposición) si no es el que ya está. Devuelve true si se va a
     * cargar (mientras tanto el gráfico es el de la verificación).
     */
    public boolean seleccionar(int modelo, int hipotesis) {
        String clave = modelo + ";" + hipotesis;
        if (clave.equals(claveCargada)) return false;
        claveCargada = clave;
        int g = ++generacion;
        esperar("Refinando con Nexus...");
        hilo.execute(() -> cargarEnHilo(g, modelo, hipotesis));
        return true;
    }

    /** true si ya hay un modelo de Nexus cargado (el gráfico es el del editor). */
    public boolean tieneModelo() {
        return estado != null;
    }

    /** Para saber cuándo hay (o deja de haber) un modelo cargado al que añadir componentes. */
    public void alCambiarModelo(Runnable r) {
        alCambiarModelo.add(r);
    }

    /**
     * Añade al espectro una componente nueva (singlete, doblete, sextete, doblete_dist o
     * sextete_dist) con su IS (mm/s), QS o 2ε (mm/s) y campo (T), y la elige para editarla.
     */
    public void anadir(String tipo, double is, double qs, double campo) {
        if (estado == null || cambiandoComponentes) return;
        List<double[]> valores = valores();
        cambiarComponentes("Añadiendo la componente...", m -> m.anadir(tipo, is, qs, campo, valores), -1);
    }

    private void quitar() {
        if (estado == null || cambiandoComponentes || seleccion < originales) return;
        int i = seleccion;
        List<double[]> valores = valores();
        cambiarComponentes("Quitando la componente...", m -> m.quitar(i, valores), i);
    }

    private interface PeticionComponentes {
        MotorEditor.Estado pedir(MotorEditor motor) throws IOException;
    }

    /**
     * Añade (quitada = -1) o quita una componente en el motor. Mientras tanto no se piden más
     * espectros (el motor espera otro número de componentes); los cambios hechos entretanto se
     * quedan en los controles y se envían al terminar.
     */
    private void cambiarComponentes(String texto, PeticionComponentes peticion, int quitada) {
        int g = generacion;
        cambiandoComponentes = true;
        botonQuitar.setEnabled(false);
        botonAjustar.setEnabled(false);
        lblAjuste.setText(texto);
        hilo.execute(() -> {
            try {
                MotorEditor.Estado e = peticion.pedir(motor);
                SwingUtilities.invokeLater(() -> {
                    terminarCambio();
                    if (g == generacion) aplicarComponentes(e, quitada);
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    terminarCambio();
                    lblAjuste.setText("<html><div style='width:300px'>No se pudo: " + e.getMessage() + "</div></html>");
                });
            }
        });
    }

    private void terminarCambio() {
        cambiandoComponentes = false;
        botonQuitar.setEnabled(true);
        botonAjustar.setEnabled(true);
        lblAjuste.setText(" ");
    }

    // Las componentes tras añadir o quitar una: las demás conservan lo hecho en los controles
    private void aplicarComponentes(MotorEditor.Estado e, int quitada) {
        estado = e;
        reglas = new ArrayList<>(e.reglas());
        if (quitada >= 0) {
            comps.remove(quitada);
            seleccion = Math.min(quitada, comps.size() - 1);
        } else {
            Comp nueva = new Comp(e.componentes().get(e.componentes().size() - 1));
            comps.add(nueva);
            if (modoFisico) {
                // Sus controles físicos, como al entrar en Mod Physic; el campo externo es de la medida
                double ext = campoExterno, angulo = anguloCampo;
                derivarFisicos(nueva);
                campoExterno = ext;
                anguloCampo = angulo;
                aplicarFisicos(nueva);
            }
            seleccion = comps.size() - 1;
        }
        rellenarCombo();
        mostrarComponente();
        grafico.setResaltado(seleccion);
        mostrarCurvas(e.curvas());
        programarCalculo();   // con lo cambiado mientras tanto en los controles
    }

    /** Cierra el motor (al cerrar la ventana). */
    public void cerrar() {
        generacion++;
        hilo.execute(() -> {
            if (motor != null) motor.close();
            motor = null;
        });
        hilo.shutdown();
    }

    private void cargarEnHilo(int g, int modelo, int hipotesis) {
        if (motor == null || g != generacion) return;
        try {
            MotorEditor.Estado e = motor.cargar(modelo, hipotesis);
            SwingUtilities.invokeLater(() -> {
                if (g == generacion) cargarEstado(e);
            });
        } catch (IOException e) {
            SwingUtilities.invokeLater(() -> fallo(g, e));
        }
    }

    private void esperar(String texto) {
        lblEstado.setText(texto);
        contenido.setVisible(false);
        estado = null;
        alCambiarModelo.forEach(Runnable::run);
        revalidate();
    }

    private void fallo(int g, IOException e) {
        if (g != generacion) return;
        lblEstado.setText("<html><div style='width:300px'>No se puede editar: " + e.getMessage() + "</div></html>");
        contenido.setVisible(false);
        estado = null;
        alCambiarModelo.forEach(Runnable::run);
        revalidate();
    }

    // Pide el espectro con los valores actuales; si llegan más cambios mientras se calcula, solo
    // se calcula el último
    private void programarCalculo() {
        if (estado == null || cargando || cambiandoComponentes) return;
        Peticion p = new Peticion(generacion, valores());
        if (pendiente.getAndSet(p) == null) hilo.execute(this::calcularPendiente);
    }

    private void calcularPendiente() {
        Peticion p = pendiente.getAndSet(null);
        if (p == null || motor == null || p.generacion() != generacion) return;
        try {
            MotorEditor.Curvas c = motor.calcular(p.valores());
            SwingUtilities.invokeLater(() -> {
                if (p.generacion() == generacion) mostrarCurvas(c);
            });
        } catch (IOException e) {
            SwingUtilities.invokeLater(() -> lblEstado.setText("Error del motor: " + e.getMessage()));
        }
    }

    private List<double[]> valores() {
        List<double[]> lista = new ArrayList<>();
        for (Comp c : comps) lista.add(c.v.clone());
        return lista;
    }

    private void ajustar() {
        List<String> libres = new ArrayList<>();
        for (int i = 0; i < comps.size(); i++) {
            for (String clave : comps.get(i).libres) {
                if (modoFisico && clave.equals("campo")) continue;
                if (reglaDe(i, clave) != null) continue;   // sigue a su referencia
                // σ, δ₁ y ε₁ solo en las componentes que los tienen
                if (Set.of("sigma", "d1", "e1").contains(clave) && !admite(comps.get(i).tipo, clave)) continue;
                libres.add(i + ":" + clave);
            }
        }
        if (libres.isEmpty()) {
            lblAjuste.setText("<html><div style='width:300px'>Marque como «libre» algún parámetro.</div></html>");
            return;
        }
        if (estado == null || cambiandoComponentes) return;
        int g = generacion;
        List<double[]> valores = valores();
        botonAjustar.setEnabled(false);
        lblAjuste.setText("Ajustando con Nexus...");
        hilo.execute(() -> {
            try {
                MotorEditor.Estado e = motor.ajustar(libres, valores);
                SwingUtilities.invokeLater(() -> {
                    botonAjustar.setEnabled(true);
                    if (g == generacion) aplicarAjuste(e, libres);
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    botonAjustar.setEnabled(true);
                    lblAjuste.setText("<html><div style='width:300px'>No se pudo ajustar: " + e.getMessage() + "</div></html>");
                });
            }
        });
    }

    // ------------------------------------------------------------ Estado

    private void cargarEstado(MotorEditor.Estado e) {
        inicial = e;
        temperaturaRef = e.temperatura();
        temperatura = temperaturaRef;
        campoExterno = 0;
        anguloCampo = 0;
        comps.clear();
        for (MotorEditor.Componente c : e.componentes()) comps.add(new Comp(c));
        originales = comps.size();
        estado = e;
        reglas = new ArrayList<>(e.reglas());
        if (modoFisico) for (Comp c : comps) derivarFisicos(c);
        seleccion = 0;
        rellenarCombo();
        contenido.setVisible(true);
        lblAjuste.setText(" ");
        mostrarComponente();
        grafico.setResaltado(seleccion);
        mostrarCurvas(e.curvas());
        alCambiarModelo.forEach(Runnable::run);
        revalidate();
    }

    // El desplegable de componentes, con la elegida (seleccion)
    private void rellenarCombo() {
        cargando = true;
        comboComp.removeAllItems();
        for (int i = 0; i < comps.size(); i++) {
            Comp c = comps.get(i);
            MotorEditor.Fase f = estado.fases().get(c.fase);
            comboComp.addItem((i + 1) + " · " + c.tipo.replace("_dist", " (distrib.)") + " — " + f.nombre());
        }
        if (!comps.isEmpty()) comboComp.setSelectedIndex(seleccion);
        cargando = false;
    }

    // Vuelve al refinamiento (también la escala y el fondo, que «Ajustar» reajusta), con las mismas casillas «libre»
    private void restaurar() {
        if (estado == null || cambiandoComponentes) return;
        int g = generacion, sel = seleccion;
        Map<Integer, Set<String>> libres = new HashMap<>();
        for (int i = 0; i < comps.size(); i++) libres.put(i, comps.get(i).libres);
        hilo.execute(() -> {
            try {
                MotorEditor.Estado e = motor.restaurar();
                SwingUtilities.invokeLater(() -> {
                    if (g != generacion) return;
                    cargarEstado(e);
                    for (int i = 0; i < comps.size(); i++) comps.get(i).libres.addAll(libres.getOrDefault(i, Set.of()));
                    comboComp.setSelectedIndex(Math.min(sel, comps.size() - 1));
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> lblEstado.setText("Error del motor: " + e.getMessage()));
            }
        });
    }

    // Los valores ajustados pasan a las componentes; en Mod Physic, el IS se refiere otra vez a T₀
    private void aplicarAjuste(MotorEditor.Estado e, List<String> libres) {
        for (int i = 0; i < comps.size(); i++) {
            Comp c = comps.get(i);
            System.arraycopy(e.componentes().get(i).valores(), 0, c.v, 0, c.v.length);
            if (modoFisico) c.is0 = c.v[IS] - dopplerRelativo(c);
        }
        estado = e;
        reglas = new ArrayList<>(e.reglas());
        mostrarComponente();
        mostrarCurvas(e.curvas());
        List<String> partes = new ArrayList<>();
        for (String l : libres) {
            Double s = e.errores().get(l);
            String[] p = l.split(":");
            int i = Integer.parseInt(p[0]);
            double valor = comps.get(i).v[MotorEditor.CLAVES.indexOf(p[1])];
            partes.add(String.format("%d·%s %s", i + 1, p[1], conError(valor, s == null ? Double.NaN : s)));
        }
        lblAjuste.setText(String.format("<html><div style='width:300px'>Ajustado: χ² reducido %.3f<br><small>%s</small></div></html>",
                e.curvas().chi2Reducido(), String.join(" · ", partes)));
    }

    private void mostrarCurvas(MotorEditor.Curvas c) {
        VerificarEspectro.Modelo m = new VerificarEspectro.Modelo(0, c.chi2Reducido(), "", "", estado.datos(), c.ajuste(),
                c.componentes(), List.of(), List.of());
        grafico.setModelo(estado.velocidad(), m, 1.0);
        lblEstado.setText(String.format("<html>Nexus: χ² reducido <b>%.3f</b> (refinado %.3f)</html>",
                c.chi2Reducido(), inicial.curvas().chi2Reducido()));
    }

    // ------------------------------------------------------------ Física

    // Doppler de segundo orden a la temperatura actual respecto a la del refinamiento (0 sin datos)
    private double dopplerRelativo(Comp c) {
        if (isotopo == null) return 0.0;
        return FisicaMossbauer.dopplerSegundoOrden(temperatura, c.debye, isotopo[1])
                - FisicaMossbauer.dopplerSegundoOrden(temperaturaRef, c.debye, isotopo[1]);
    }

    private double spin(Comp c) {
        String[] p = c.spin.split("/");
        return p.length == 2 ? Double.parseDouble(p[0]) / Double.parseDouble(p[1]) : Double.parseDouble(c.spin);
    }

    private double imanacion(Comp c) {
        return FisicaMossbauer.imanacionReducida(temperatura, c.temperaturaOrden, spin(c));
    }

    /**
     * Controles físicos de la componente que reproducen sus valores de Nexus a la temperatura
     * actual (sin campo externo): así entrar en Mod Physic no cambia el espectro.
     */
    private void derivarFisicos(Comp c) {
        campoExterno = 0;
        anguloCampo = 0;
        c.debye = debyeDe(c.v[F]);
        c.is0 = c.v[IS] - dopplerRelativo(c);
        String[] m = magnetismo.get(estado.fases().get(c.fase).materialNexus());
        c.supuesto = false;
        if (m != null) {
            c.spin = m[0];
            c.temperaturaOrden = Double.parseDouble(m[1]);
            c.antiferro = m[3].equalsIgnoreCase("AF");
            c.campoSaturacion = Double.parseDouble(m[2]);
        } else {
            c.spin = "0";
            c.temperaturaOrden = 0;
            c.antiferro = false;
            c.campoSaturacion = 0;
        }
        if (c.v[CAMPO] > 0.5) {
            if (imanacion(c) <= 0) {
                // Sin datos magnéticos (o incompatibles con el campo medido): unos supuestos
                c.spin = SPIN_SUPUESTO;
                c.temperaturaOrden = Math.max(ORDEN_SUPUESTO, 1.5 * temperatura);
                c.antiferro = false;
                c.supuesto = true;
            }
            c.campoSaturacion = c.v[CAMPO] / imanacion(c);
        } else if (imanacion(c) > 0) {
            c.campoSaturacion = 0;   // el material está ordenado pero la componente no tiene campo
        }
        c.polvo = c.v[ISO] > 0.5;
        c.razonSextete = c.polvo ? 2.0 : FisicaMossbauer.razonSextete(c.v[THETA]);
        c.razonDoblete = c.polvo ? 1.0 : FisicaMossbauer.razonDoblete(c.v[BETA]);
    }

    // θ Debye que da el factor f a la temperatura actual (f crece con θ); 300 K sin datos del isótopo
    private double debyeDe(double f) {
        if (isotopo == null) return 300.0;
        double bajo = 5, alto = 5000;
        if (f <= FisicaMossbauer.lambMoessbauer(temperatura, bajo, isotopo[0], isotopo[1])) return bajo;
        if (f >= FisicaMossbauer.lambMoessbauer(temperatura, alto, isotopo[0], isotopo[1])) return alto;
        for (int k = 0; k < 60; k++) {
            double medio = Math.sqrt(bajo * alto);
            if (FisicaMossbauer.lambMoessbauer(temperatura, medio, isotopo[0], isotopo[1]) < f) bajo = medio; else alto = medio;
        }
        return Math.sqrt(bajo * alto);
    }

    // Valores de Nexus de la componente a partir de sus controles físicos (como ControlesFisicos)
    private void aplicarFisicos(Comp c) {
        c.v[IS] = c.is0 + dopplerRelativo(c);
        if (isotopo != null) c.v[F] = FisicaMossbauer.lambMoessbauer(temperatura, c.debye, isotopo[0], isotopo[1]);
        double interno = c.campoSaturacion * imanacion(c);
        c.v[CAMPO] = interno == 0 ? campoExterno : c.antiferro ? Math.hypot(interno, campoExterno) : Math.abs(interno - campoExterno);
        boolean orientado = campoExterno > 0 && !(c.antiferro && interno > 0);
        boolean iso = c.polvo && !orientado;
        double theta = orientado ? anguloCampo : iso ? 0.0 : FisicaMossbauer.anguloSextete(c.razonSextete);
        c.v[THETA] = theta;
        // En el sextete el gradiente va con el campo (el QS de Nexus es 2ε); en el doblete, según A+/A-
        c.v[BETA] = iso ? 0.0 : c.gradienteConCampo() ? theta : FisicaMossbauer.anguloDoblete(c.razonDoblete);
        c.v[ISO] = iso ? 1.0 : 0.0;
    }

    // Lo que es de la fase (espesor, f, θ Debye) es igual en todas sus componentes
    private void propagarFase(Comp origen) {
        for (Comp c : comps) {
            if (c != origen && c.fase == origen.fase) {
                c.v[ESPESOR] = origen.v[ESPESOR];
                c.v[F] = origen.v[F];
                c.debye = origen.debye;
            }
        }
    }

    private void cambiarModo(boolean fisico, boolean simple) {
        if (fisico == modoFisico && simple == modoSimple) return;
        boolean entraFisico = fisico && !modoFisico;
        modoFisico = fisico;
        modoSimple = simple;
        if (entraFisico) {
            for (Comp c : comps) derivarFisicos(c);
        }
        mostrarComponente();
        programarCalculo();
    }

    // ------------------------------------------------------------ Controles

    private Comp actual() {
        return comps.isEmpty() ? null : comps.get(Math.min(seleccion, comps.size() - 1));
    }

    // Tras un cambio en un control: recalcula lo derivado y pide el espectro
    private void cambio(Runnable accion) {
        Comp c = actual();
        if (c == null || cargando) return;
        accion.run();
        propagarFase(c);
        if (modoFisico) {
            for (Comp k : comps) aplicarFisicos(k);
        }
        aplicarReglas();
        mostrarForma(c);
        mostrarResultadoFisico(c);
        programarCalculo();
    }

    private void conectarControles() {
        filaIs.alCambiar = x -> cambio(() -> {
            if (modoFisico) actual().is0 = x; else actual().v[IS] = x;
        });
        filaQs.alCambiar = x -> cambio(() -> actual().v[QS] = x);
        filaEta.alCambiar = x -> cambio(() -> actual().v[ETA] = x);
        filaEns.alCambiar = x -> cambio(() -> actual().v[ENS] = x);
        filaSigma.alCambiar = x -> cambio(() -> actual().v[SIGMA] = Math.max(0, x));
        filaEspesor.alCambiar = x -> cambio(() -> actual().v[ESPESOR] = Math.max(0.1, x));
        filaCampo.alCambiar = x -> cambio(() -> {
            Comp c = actual();
            c.v[CAMPO] = Math.max(0, x);
            if (c.gradienteConCampo()) c.v[BETA] = c.v[THETA];
        });
        filaTheta.alCambiar = x -> cambio(() -> {
            actual().v[THETA] = x;
            if (actual().gradienteConCampo()) actual().v[BETA] = x;
        });
        filaBeta.alCambiar = x -> cambio(() -> actual().v[BETA] = x);
        filaF.alCambiar = x -> cambio(() -> actual().v[F] = Math.max(0.001, Math.min(1, x)));
        checkIso.addActionListener(e -> {
            cambio(() -> actual().v[ISO] = checkIso.isSelected() ? 1 : 0);
            habilitarAngulos();
        });

        filaTemperatura.alCambiar = x -> cambio(() -> temperatura = Math.max(1, x));
        filaCampoExt.alCambiar = x -> cambio(() -> campoExterno = Math.max(0, x));
        filaAnguloCampo.alCambiar = x -> cambio(() -> anguloCampo = x);
        filaDebye.alCambiar = x -> cambio(() -> {
            // El IS a T₀ se conserva: cambia el Doppler de segundo orden a la temperatura actual
            actual().debye = Math.max(5, x);
        });
        filaOrden.alCambiar = x -> cambio(() -> actual().temperaturaOrden = Math.max(0, x));
        filaSaturacion.alCambiar = x -> cambio(() -> actual().campoSaturacion = Math.max(0, x));
        comboSpin.addActionListener(e -> cambio(() -> actual().spin = (String) comboSpin.getSelectedItem()));
        comboOrden.addActionListener(e -> cambio(() -> actual().antiferro = comboOrden.getSelectedIndex() == 1));
        checkPolvo.addActionListener(e -> {
            cambio(() -> actual().polvo = checkPolvo.isSelected());
            habilitarAngulos();
        });
        filaA23.alCambiar = x -> cambio(() -> actual().razonSextete = Math.max(0, Math.min(4, x)));

        filaCampoS.alCambiar = filaCampo.alCambiar;
        checkPolvoS.addActionListener(e -> {
            cambio(() -> actual().v[ISO] = checkPolvoS.isSelected() ? 1 : 0);
            formaRazon = "";
            mostrarForma(actual());
        });
        filaRazonS.alCambiar = x -> cambio(() -> fijarRazon(actual(), x));
        filaD1.alCambiar = x -> cambio(() -> actual().v[D1] = x);
        filaE1.alCambiar = x -> cambio(() -> actual().v[E1] = x);
        filaAdoblete.alCambiar = x -> cambio(() -> actual().razonDoblete = Math.max(0.6, Math.min(3, x)));
    }

    // Pone en los controles los valores de la componente elegida, con intervalos alrededor de ellos
    private void mostrarComponente() {
        Comp c = actual();
        if (c == null) return;
        cargando = true;
        boolean distCampo = c.tipo.equals("sextete_dist");
        MotorEditor.Fase fase = estado.fases().get(c.fase);
        long hermanas = comps.stream().filter(k -> k.fase == c.fase).count();
        lblFase.setText("<html><small>Fase: " + fase.nombre()
                + ("-".equals(fase.materialNexus()) ? " (material genérico)" : " (" + fase.materialNexus() + ")")
                + (hermanas > 1 ? String.format(" · peso en la fase %.2f", estado.componentes().get(seleccion).peso()) : "")
                + "</small></html>");
        botonQuitar.setVisible(seleccion >= originales);

        double is = modoFisico ? c.is0 : c.v[IS];
        filaIs.setNombre(modoFisico ? String.format("IS a %.0f K", temperaturaRef) : "IS");
        filaIs.mostrar(is, is - 1.5, is + 1.5);
        filaQs.mostrar(c.v[QS], c.v[QS] - 2, c.v[QS] + 2);
        filaEta.mostrar(c.v[ETA], 0, 1);
        filaEns.mostrar(c.v[ENS], 0.5, Math.max(10, 3 * c.v[ENS]));
        filaSigma.setUnidad(distCampo ? "T" : "mm/s");
        filaSigma.mostrar(c.v[SIGMA], 0, Math.max(distCampo ? 5 : 0.5, 3 * c.v[SIGMA]));
        filaSigma.panel.setVisible(c.tipo.endsWith("_dist"));
        filaEspesor.mostrar(c.v[ESPESOR], 0, Math.max(1000, 3 * c.v[ESPESOR]));

        panelNexus.setVisible(!modoFisico && !modoSimple);
        panelFisico.setVisible(modoFisico);
        panelSimple.setVisible(modoSimple);
        panelReglas.setVisible(modoSimple);
        filaCampoS.mostrar(c.v[CAMPO], 0, Math.max(60, 1.5 * c.v[CAMPO]));
        checkPolvoS.setSelected(c.v[ISO] > 0.5);
        boolean distSextete = c.tipo.equals("sextete_dist");
        double rango = distSextete ? 0.05 : 1.0;
        // La unidad en el nombre: «mm/s/T» no cabe en la columna de unidades
        filaD1.setNombre(distSextete ? "δ₁ (mm/s/T)" : "δ₁");
        filaD1.mostrar(c.v[D1], c.v[D1] - rango, c.v[D1] + rango);
        filaD1.panel.setVisible(c.tipo.endsWith("_dist"));
        filaE1.mostrar(c.v[E1], c.v[E1] - 0.05, c.v[E1] + 0.05);
        filaE1.panel.setVisible(distSextete);
        formaRazon = "";
        filaCampo.mostrar(c.v[CAMPO], 0, Math.max(60, 1.5 * c.v[CAMPO]));
        filaTheta.mostrar(c.v[THETA], 0, 180);
        filaBeta.mostrar(c.v[BETA], 0, 180);
        checkIso.setSelected(c.v[ISO] > 0.5);
        filaF.mostrar(c.v[F], 0, 1);

        filaTemperatura.mostrar(temperatura, 1, 1500);
        filaCampoExt.mostrar(campoExterno, 0, 15);
        filaAnguloCampo.mostrar(anguloCampo, 0, 180);
        filaDebye.mostrar(c.debye, 50, Math.max(1000, 1.5 * c.debye));
        comboSpin.setSelectedItem(c.spin);
        comboOrden.setSelectedIndex(c.antiferro ? 1 : 0);
        filaOrden.mostrar(c.temperaturaOrden, 0, Math.max(1500, 1.2 * c.temperaturaOrden));
        filaSaturacion.mostrar(c.campoSaturacion, 0, Math.max(70, 1.2 * c.campoSaturacion));
        checkPolvo.setSelected(c.polvo);
        filaA23.mostrar(c.razonSextete, 0, 4);
        filaAdoblete.mostrar(c.razonDoblete, 0.6, 3);
        lblSupuesto.setText(c.supuesto ? "<html><div style='width:290px'><small>⚠ Sin datos magnéticos del material: "
                + "spin y T de orden supuestos (edítelos).</small></div></html>" : "");
        lblSupuesto.setVisible(c.supuesto);

        // La casilla «libre» del campo solo en Mod Nexus (en Mod Physic el campo sale de los controles)
        for (Fila f : new Fila[] {filaIs, filaQs, filaEta, filaEns, filaEspesor, filaCampo, filaSigma, filaCampoS, filaD1, filaE1}) {
            f.libre.setSelected(c.libres.contains(f.claveLibre));
        }
        filaCampo.libre.setVisible(!modoFisico);
        mostrarLigados();
        rellenarReglas();
        habilitarAngulos();
        mostrarForma(c);
        mostrarResultadoFisico(c);
        cargando = false;
        revalidate();
        repaint();
    }

    // Lo que depende de la forma actual (una componente puede pasar de singlete a doblete o a
    // sextete al darle QS o campo): el nombre del QS y si β va con el campo
    private void mostrarForma(Comp c) {
        String forma = c.forma();
        filaQs.setNombre(c.v[CAMPO] > 0.05 ? "QS / 2ε" : "QS");
        filaQs.setAyuda(c.v[CAMPO] > 0.05 ? "Con campo y el gradiente paralelo a él, el parámetro de Nexus es 2ε" : "Desdoblamiento cuadrupolar");
        String texto = forma.equals(c.base()) ? "" : "Ahora es un " + forma + " (en el ajuste, " + c.base() + ")";
        lblForma.setText(texto.isEmpty() ? " " : "<html><small><b>" + texto + "</b></small></html>");
        // Mod Simple: la razón de áreas que corresponde a la forma actual (se pone al cambiar de forma)
        String razon = c.v[CAMPO] > 0.05 ? "sextete" : Math.abs(c.v[QS]) > 0.005 ? "doblete" : "singlete";
        if (!razon.equals(formaRazon)) {
            formaRazon = razon;
            boolean iso = c.v[ISO] > 0.5;
            filaRazonS.panel.setVisible(!razon.equals("singlete"));
            if (razon.equals("sextete")) {
                filaRazonS.setNombre("A2/A3");
                filaRazonS.setAyuda("Razón entre las áreas de las líneas 2 y 3 del sextete (3 : x : 1); "
                        + "al cambiarla, la componente deja de ser de polvo");
                filaRazonS.mostrar(iso ? 2.0 : FisicaMossbauer.razonSextete(c.v[THETA]), 0, 4);
            } else if (razon.equals("doblete")) {
                filaRazonS.setNombre("A+/A−");
                filaRazonS.setAyuda("Razón entre las áreas de la línea de mayor y de menor velocidad del doblete; "
                        + "al cambiarla, la componente deja de ser de polvo");
                filaRazonS.mostrar(iso ? 1.0 : FisicaMossbauer.razonDoblete(c.v[BETA]), 0.6, 3);
            }
        }
        habilitarAngulos();
    }

    // Mod Simple: razón de áreas → ángulos de Nexus (como en los controles físicos), sin polvo
    private void fijarRazon(Comp c, double r) {
        c.v[ISO] = 0;
        if (c.v[CAMPO] > 0.05) {
            c.razonSextete = Math.max(0, Math.min(4, r));
            c.v[THETA] = FisicaMossbauer.anguloSextete(c.razonSextete);
            if (c.gradienteConCampo()) c.v[BETA] = c.v[THETA];
        } else {
            c.razonDoblete = Math.max(0.6, Math.min(3, r));
            c.v[BETA] = FisicaMossbauer.anguloDoblete(c.razonDoblete);
        }
        checkPolvoS.setSelected(false);
    }

    // ------------------------------------------------------------ Restricciones (Mod Simple)

    /** Si una componente del tipo dado tiene el parámetro (como editor.admite). */
    private static boolean admite(String tipo, String clave) {
        return switch (clave) {
            case "qs" -> !tipo.startsWith("singlete");
            case "campo" -> tipo.startsWith("sextete");
            case "sigma", "d1" -> tipo.endsWith("_dist");
            case "e1" -> tipo.equals("sextete_dist");
            default -> true;
        };
    }

    private static String nombreParametro(String clave) {
        for (String[] l : LIGABLES) if (l[0].equals(clave)) return l[1];
        return clave;
    }

    private MotorEditor.Regla reglaDe(int j, String clave) {
        for (MotorEditor.Regla r : reglas) if (r.j() == j && r.clave().equals(clave)) return r;
        return null;
    }

    private static String describir(MotorEditor.Regla r) {
        String nombre = nombreParametro(r.clave());
        String k = Math.abs(r.k() - 1) < 1e-12 ? "" : numero(r.k()) + " × ";
        String c = Math.abs(r.c()) < 1e-12 ? "" : " " + (r.c() < 0 ? "−" : "+") + " " + numero(Math.abs(r.c()));
        return String.format("%s de %d = %s%s de %d%s", nombre, r.j() + 1, k, nombre, r.i() + 1, c);
    }

    // Con 4 cifras significativas y sin ceros de más: 0.1, 1.25, 2
    private static String numero(double x) {
        return new java.math.BigDecimal(x).round(new java.math.MathContext(4)).stripTrailingZeros().toPlainString();
    }

    // Los valores de los parámetros ligados, a partir de los de su referencia (como en el motor)
    private void aplicarReglas() {
        for (MotorEditor.Regla r : reglas) {
            if (r.j() >= comps.size() || r.i() >= comps.size()) continue;
            int k = MotorEditor.CLAVES.indexOf(r.clave());
            comps.get(r.j()).v[k] = r.k() * comps.get(r.i()).v[k] + r.c();
        }
    }

    // Los controles de los parámetros ligados de la componente elegida, desactivados (en los tres modos)
    private void mostrarLigados() {
        Fila[] filas = {filaIs, filaQs, filaEta, filaEns, filaSigma, filaCampo, filaCampoS, filaD1, filaE1};
        for (Fila f : filas) {
            MotorEditor.Regla r = reglaDe(seleccion, f.claveLibre);
            f.setLigado(r == null ? null : "Ligado: " + describir(r) + " (se quita en Mod Simple)");
        }
    }

    // La lista de restricciones y los desplegables para añadir otra
    private void rellenarReglas() {
        listaReglas.removeAll();
        if (reglas.isEmpty()) {
            izquierda(listaReglas, new JLabel("<html><small>Ninguna.</small></html>"));
        }
        for (MotorEditor.Regla r : reglas) {
            JPanel fila = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 0));
            JButton quitar = new JButton("✕");
            quitar.setMargin(new java.awt.Insets(0, 4, 0, 4));
            quitar.setToolTipText("Quita esta restricción");
            quitar.addActionListener(e -> quitarRegla(r));
            fila.add(quitar);
            fila.add(new JLabel(describir(r)));
            izquierda(listaReglas, fila);
        }
        Comp c = actual();
        boolean antes = cargando;
        cargando = true;
        comboParam.removeAllItems();
        clavesParam.clear();
        if (c != null) {
            for (String[] l : LIGABLES) {
                if (admite(c.tipo, l[0]) && reglaDe(seleccion, l[0]) == null) {
                    clavesParam.add(l[0]);
                    comboParam.addItem(l[1]);
                }
            }
        }
        cargando = antes;
        rellenarReferencias();
        listaReglas.revalidate();
    }

    private void rellenarReferencias() {
        comboRef.removeAllItems();
        indicesRef.clear();
        int p = comboParam.getSelectedIndex();
        if (p >= 0) {
            String clave = clavesParam.get(p);
            for (int i = 0; i < comps.size(); i++) {
                // Ni ella misma ni una cuyo parámetro ya está ligado (no hay cadenas)
                if (i == seleccion || !admite(comps.get(i).tipo, clave) || reglaDe(i, clave) != null) continue;
                indicesRef.add(i);
                comboRef.addItem("componente " + (i + 1));
            }
        }
        botonLigar.setEnabled(!indicesRef.isEmpty() && !cambiandoComponentes);
    }

    private void ligar() {
        Comp c = actual();
        int p = comboParam.getSelectedIndex(), r = comboRef.getSelectedIndex();
        if (c == null || estado == null || cambiandoComponentes || p < 0 || r < 0) return;
        double k, desplazamiento;
        try {
            k = Double.parseDouble(txtK.getText().trim().replace(',', '.'));
            desplazamiento = Double.parseDouble(txtC.getText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            lblAjuste.setText("<html><div style='width:300px'>k y c deben ser números.</div></html>");
            return;
        }
        String clave = clavesParam.get(p);
        List<MotorEditor.Regla> nuevas = new ArrayList<>(reglas);
        nuevas.add(new MotorEditor.Regla(seleccion, clave, indicesRef.get(r), k, desplazamiento));
        enviarReglas(nuevas);
    }

    private void quitarRegla(MotorEditor.Regla r) {
        List<MotorEditor.Regla> nuevas = new ArrayList<>(reglas);
        nuevas.remove(r);
        enviarReglas(nuevas);
    }

    // Las reglas al motor; responde con los valores de los ligados ya aplicados
    private void enviarReglas(List<MotorEditor.Regla> nuevas) {
        if (estado == null || cambiandoComponentes) return;
        int g = generacion;
        List<double[]> valores = valores();
        botonLigar.setEnabled(false);
        hilo.execute(() -> {
            try {
                MotorEditor.Estado e = motor.restringir(nuevas, valores);
                SwingUtilities.invokeLater(() -> {
                    if (g != generacion) return;
                    for (int i = 0; i < comps.size(); i++) {
                        System.arraycopy(e.componentes().get(i).valores(), 0, comps.get(i).v, 0, comps.get(i).v.length);
                    }
                    estado = e;
                    reglas = new ArrayList<>(e.reglas());
                    // Un parámetro ligado ya no se ajusta por sí solo
                    for (MotorEditor.Regla r : reglas) comps.get(r.j()).libres.remove(r.clave());
                    lblAjuste.setText(" ");
                    mostrarComponente();
                    mostrarCurvas(e.curvas());
                });
            } catch (IOException e) {
                SwingUtilities.invokeLater(() -> {
                    botonLigar.setEnabled(true);
                    lblAjuste.setText("<html><div style='width:300px'>No se pudo ligar: " + e.getMessage() + "</div></html>");
                });
            }
        });
    }

    private void habilitarAngulos() {
        Comp c = actual();
        if (c == null) return;
        boolean iso = c.v[ISO] > 0.5;
        filaTheta.setEnabled(!iso && c.v[CAMPO] > 0.05);
        // Con el gradiente ligado al campo, β es θ
        filaBeta.setEnabled(!iso && !c.gradienteConCampo());
        boolean polvo = c.polvo;
        filaA23.setEnabled(!polvo);
        filaAdoblete.setEnabled(!polvo);
    }

    private void mostrarResultadoFisico(Comp c) {
        if (!modoFisico) return;
        double interno = c.campoSaturacion * imanacion(c);
        StringBuilder sb = new StringBuilder("<html><div style='width:290px'><small>");
        sb.append(String.format("f = %.3f · IS = %.3f mm/s (Doppler 2º orden %+.3f)<br>", c.v[F], c.v[IS], dopplerRelativo(c)));
        sb.append(String.format("B interno %.2f T · <b>B efectivo %.2f T</b>", interno, c.v[CAMPO]));
        if (c.v[ISO] < 0.5 && c.v[CAMPO] > 0) sb.append(String.format(" · θ %.1f°", c.v[THETA]));
        if (c.v[ISO] < 0.5 && Math.abs(c.v[QS]) > 0.005 && !c.gradienteConCampo()) sb.append(String.format(" · β %.1f°", c.v[BETA]));
        sb.append("</small></div></html>");
        lblFisica.setText(sb.toString());
    }

    private void cargarDatos() {
        for (String[] p : ControlesFisicos.leerPares("DatosIsotopos.txt")) {
            String[] v = p[1].split(";");
            try {
                datosIsotopos.put(p[0], new double[] {Double.parseDouble(v[0]), Double.parseDouble(v[1])});
            } catch (NumberFormatException | ArrayIndexOutOfBoundsException e) {
                System.out.println("Línea ignorada en DatosIsotopos.txt: " + p[0]);
            }
        }
        for (String[] p : ControlesFisicos.leerPares("MagnetismoMateriales.txt")) {
            String[] v = p[1].split(";");
            if (v.length == 4) magnetismo.put(p[0], new String[] {v[0].trim(), v[1].trim(), v[2].trim(), v[3].trim()});
        }
    }

    private static String conError(double valor, double error) {
        int decimales = Double.isNaN(error) || error <= 0 ? 3 : Math.max(0, Math.min(4, 1 - (int) Math.floor(Math.log10(error))));
        return Double.isNaN(error) ? String.format(Locale.ROOT, "%." + decimales + "f", valor)
                : String.format(Locale.ROOT, "%." + decimales + "f ± %." + decimales + "f", valor, error);
    }

    private static JPanel bloque(String titulo) {
        JPanel p = new JPanel();
        p.setLayout(new BoxLayout(p, BoxLayout.Y_AXIS));
        p.setBorder(BorderFactory.createTitledBorder(titulo));
        p.setAlignmentX(0f);
        return p;
    }

    // Alineado a la izquierda; los desplegables y las filas de controles no se estiran a lo alto
    private static void izquierda(JPanel panel, JComponent c) {
        c.setAlignmentX(0f);
        if (c instanceof JComboBox || c.getClass() == JPanel.class) {
            c.setMaximumSize(new Dimension(Integer.MAX_VALUE, c.getPreferredSize().height));
        }
        panel.add(c);
    }

    /**
     * Una fila nombre / slider / valor / «libre». El slider recorre un intervalo alrededor del
     * valor; en el campo de texto se puede escribir cualquier valor (amplía el intervalo).
     */
    private final class Fila {
        private static final int PASOS = 1000;
        final JPanel panel = new JPanel(new BorderLayout(4, 0));
        final JLabel nombre = new JLabel();
        final JSlider slider = new JSlider(0, PASOS, 0);
        final JTextField campo = new JTextField(6);
        final JLabel unidad = new JLabel();
        final JCheckBox libre = new JCheckBox("libre");
        final String claveLibre, formato;
        DoubleConsumer alCambiar = x -> { };
        private double min, max = 1;
        private boolean poniendo;

        Fila(String texto, String unidad, String formato, String claveLibre) {
            this.formato = formato;
            this.claveLibre = claveLibre;
            setNombre(texto);
            nombre.setPreferredSize(new Dimension(96, 20));
            this.unidad.setText(unidad);
            this.unidad.setPreferredSize(new Dimension(38, 20));
            campo.setHorizontalAlignment(JTextField.RIGHT);
            slider.setPreferredSize(new Dimension(100, 20));
            JPanel derecha = new JPanel(new FlowLayout(FlowLayout.LEFT, 2, 0));
            derecha.add(campo);
            derecha.add(this.unidad);
            if (claveLibre != null) {
                libre.setToolTipText("Se ajusta con «Ajustar libres»");
                libre.addActionListener(e -> {
                    Comp c = actual();
                    if (c == null) return;
                    if (libre.isSelected()) c.libres.add(claveLibre); else c.libres.remove(claveLibre);
                });
                derecha.add(libre);
            } else {
                // Mismo ancho que las filas con «libre»: los campos quedan en columna
                derecha.add(Box.createHorizontalStrut(libre.getPreferredSize().width));
            }
            panel.add(nombre, BorderLayout.WEST);
            panel.add(slider, BorderLayout.CENTER);
            panel.add(derecha, BorderLayout.EAST);
            panel.setAlignmentX(0f);
            panel.setMaximumSize(new Dimension(Integer.MAX_VALUE, 28));
            slider.addChangeListener(e -> {
                if (poniendo) return;
                double x = min + (max - min) * slider.getValue() / PASOS;
                campo.setText(String.format(Locale.ROOT, formato, x));
                alCambiar.accept(x);
            });
            campo.addActionListener(e -> leerCampo());
            campo.addFocusListener(new java.awt.event.FocusAdapter() {
                @Override public void focusLost(java.awt.event.FocusEvent e) { leerCampo(); }
            });
        }

        void setNombre(String texto) { nombre.setText(texto); }

        void setAyuda(String texto) {
            nombre.setToolTipText(texto);
            slider.setToolTipText(texto);
        }

        void setUnidad(String texto) { unidad.setText(texto); }

        void setEnabled(boolean activo) {
            slider.setEnabled(activo && !ligado);
            campo.setEnabled(activo && !ligado);
        }

        private boolean ligado;

        // Con una restricción (texto): el valor sigue a otra componente y no se toca ni se ajusta
        void setLigado(String texto) {
            ligado = texto != null;
            slider.setEnabled(!ligado);
            campo.setEnabled(!ligado);
            libre.setEnabled(!ligado);
            nombre.setEnabled(!ligado);
            campo.setToolTipText(texto);
        }

        // Valor e intervalo del slider, sin avisar del cambio
        void mostrar(double valor, double desde, double hasta) {
            poniendo = true;
            min = Math.min(desde, valor);
            max = Math.max(hasta, valor);
            if (max <= min) max = min + 1;
            slider.setValue((int) Math.round((valor - min) / (max - min) * PASOS));
            campo.setText(String.format(Locale.ROOT, formato, valor));
            poniendo = false;
        }

        private void leerCampo() {
            if (poniendo) return;
            double x;
            try {
                x = Double.parseDouble(campo.getText().trim().replace(',', '.'));
            } catch (NumberFormatException e) {
                return;
            }
            double actualSlider = min + (max - min) * slider.getValue() / PASOS;
            if (Math.abs(x - actualSlider) < 1e-12 * Math.max(1, Math.abs(x))) return;
            double ancho = max - min;
            mostrar(x, x < min ? x - 0.25 * ancho : min, x > max ? x + 0.25 * ancho : max);
            alCambiar.accept(x);
        }
    }
}
