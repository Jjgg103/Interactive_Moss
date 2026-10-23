package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.GraficoAjuste;
import com.mycompany.interactive_moss.Python_Scripts.GraficoSolapamiento;
import com.mycompany.interactive_moss.Python_Scripts.SpectrumPanel;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Componente;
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
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import javax.swing.table.DefaultTableModel;

/**
 * Una ventana del escritorio con un espectro cargado de un archivo de texto. El archivo puede
 * tener dos columnas o más (velocidad e intensidad; el resto se ignora) o una sola (cuentas por
 * canal); las líneas que no son números (cabeceras, comentarios) se ignoran.
 *
 * «Verificar» comprueba si el espectro se explica con los materiales de la biblioteca (ver
 * VerificarEspectro). Un espectro por canal necesita una calibración de Recoil (.cal) para
 * pasar a velocidad y plegarse. Lo que no coincide se puede añadir a la biblioteca.
 */
public class VentanaEspectroCargado extends JInternalFrame {
    private static final AtomicInteger contador = new AtomicInteger();
    private static final Color VERDE = new Color(0, 130, 60), NARANJA = new Color(200, 110, 0), ROJO = new Color(190, 30, 30);

    private final File archivo;
    private final boolean porCanal;
    private final int numero = contador.incrementAndGet();
    private File calibracion;

    private final JButton botonVerificar = new JButton("Verificar (" + VerificarEspectro.ISOTOPO + ")");
    private final JButton botonCalibracion = new JButton("Calibración...");
    private final JButton botonAnadir = new JButton("Añadir a la biblioteca...");
    private final JLabel lblEstado = new JLabel();
    private final JLabel lblVeredicto = new JLabel();
    private final JLabel lblDetalle = new JLabel();
    private final GraficoAjuste grafico = new GraficoAjuste();
    private final DefaultTableModel modeloTabla = new DefaultTableModel(
            new Object[] {"", "Tipo", "IS (mm/s)", "QS / 2ε (mm/s)", "B (T)", "Γ (mm/s)", "Área (%)", "Material"}, 0) {
        @Override public boolean isCellEditable(int fila, int columna) { return false; }
        @Override public Class<?> getColumnClass(int columna) { return columna == 0 ? Icon.class : Object.class; }
    };
    private final JPanel panelCentro = new JPanel(new BorderLayout());
    private final JSplitPane panelResultado;
    private VerificarEspectro.Resultado ultimo;

    private VentanaEspectroCargado(File archivo, ArrayList<Double> x, ArrayList<Double> y, boolean porCanal) {
        super("Espectro cargado: " + archivo.getName(), true, true, true, true);
        this.archivo = archivo;
        this.porCanal = porCanal;
        setToolTipText(archivo.getAbsolutePath());

        SpectrumPanel panel = new SpectrumPanel(x, y);
        panel.setColorLinea(Color.BLACK);
        if (porCanal) panel.setEjeX("Canal", "%.0f");
        panelCentro.add(panel, BorderLayout.CENTER);

        botonVerificar.setToolTipText("Descompone el espectro en singletes, dobletes y sextetes y los compara "
                + "con las huellas de los materiales de la biblioteca");
        botonVerificar.addActionListener(e -> verificar());
        botonCalibracion.setToolTipText("Archivo de calibración de Recoil (.cal) para pasar de canal a velocidad");
        botonCalibracion.addActionListener(e -> elegirCalibracion());
        botonCalibracion.setVisible(porCanal);
        botonAnadir.setToolTipText("Guarda los componentes sin identificar como un material nuevo de la biblioteca");
        botonAnadir.addActionListener(e -> anadirABiblioteca());
        lblEstado.setText(porCanal ? "Espectro por canal: hace falta una calibración" : " ");

        JPanel barra = new JPanel(new FlowLayout(FlowLayout.LEFT, 8, 4));
        barra.add(botonVerificar);
        barra.add(botonCalibracion);
        barra.add(lblEstado);

        // Resultado de la verificación: gráfico del ajuste arriba, veredicto y componentes abajo
        JTable tabla = new JTable(modeloTabla);
        tabla.getColumnModel().getColumn(0).setMaxWidth(24);
        tabla.setRowSelectionAllowed(false);
        JScrollPane scrollTabla = new JScrollPane(tabla);
        scrollTabla.setPreferredSize(new java.awt.Dimension(600, 110));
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
        panelResultado.setResizeWeight(0.7);

        add(barra, BorderLayout.NORTH);
        add(panelCentro, BorderLayout.CENTER);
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

    // Calibración de Recoil; si en la carpeta del espectro hay un solo .cal, se propone ese
    private boolean elegirCalibracion() {
        File carpeta = calibracion != null ? calibracion.getParentFile() : archivo.getParentFile();
        JFileChooser selector = new JFileChooser(carpeta);
        selector.setDialogTitle("Calibración del espectro (Recoil .cal)");
        selector.setFileFilter(new FileNameExtensionFilter("Calibración de Recoil (*.cal)", "cal"));
        File[] cals = carpeta == null ? null : carpeta.listFiles((d, n) -> n.toLowerCase().endsWith(".cal"));
        if (calibracion != null) {
            selector.setSelectedFile(calibracion);
        } else if (cals != null && cals.length == 1) {
            selector.setSelectedFile(cals[0]);
        }
        if (selector.showOpenDialog(this) != JFileChooser.APPROVE_OPTION) return false;
        calibracion = selector.getSelectedFile();
        lblEstado.setText("Calibración: " + calibracion.getName());
        return true;
    }

    private void verificar() {
        if (porCanal && calibracion == null && !elegirCalibracion()) return;
        botonVerificar.setEnabled(false);
        botonCalibracion.setEnabled(false);
        botonAnadir.setEnabled(false);
        lblEstado.setText("Verificando...");
        new SwingWorker<VerificarEspectro.Resultado, Void>() {
            @Override
            protected VerificarEspectro.Resultado doInBackground() throws Exception {
                return VerificarEspectro.verificar(archivo, calibracion, "Verificacion_" + numero);
            }

            @Override
            protected void done() {
                botonVerificar.setEnabled(true);
                botonCalibracion.setEnabled(true);
                lblEstado.setText(calibracion != null ? "Calibración: " + calibracion.getName() : " ");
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
        grafico.setResultado(r);

        modeloTabla.setRowCount(0);
        List<Componente> comps = r.componentes();
        Set<String> identificados = new LinkedHashSet<>();
        int sinIdentificar = 0;
        for (int i = 0; i < comps.size(); i++) {
            Componente c = comps.get(i);
            String material;
            if (c.material() != null) {
                identificados.add(c.material());
                material = c.material() + (c.sitio() > 1 || sitios(c.material()) > 1 ? " (sitio " + c.sitio() + ")" : "");
            } else {
                sinIdentificar++;
                material = "— sin identificar —";
            }
            modeloTabla.addRow(new Object[] {
                GraficoSolapamiento.icono(GraficoAjuste.colorComponente(i), 12), c.tipo(),
                String.format("%.3f", c.isomerShift()), Double.isNaN(c.qs()) ? "" : String.format("%.3f", c.qs()),
                Double.isNaN(c.campo()) ? "" : String.format("%.2f", c.campo()), String.format("%.3f", c.anchura()),
                String.format("%.1f", 100 * c.fraccion()), material
            });
        }

        switch (r.veredicto()) {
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
                lblVeredicto.setText("✘ No coincide con ninguno de los " + r.numMateriales() + " materiales de "
                        + VerificarEspectro.ISOTOPO + " de la biblioteca");
            }
        }
        double vmax = Math.min(-r.velocidades()[0], r.velocidades()[r.velocidades().length - 1]);
        // Campo a partir del cual las líneas 1 y 6 del sextete (±5.3123 mm/s a 33 T) quedan fuera
        double campoVisible = vmax * 33.0 / 5.3123;
        String detalle = String.format("%d componente(s), χ² reducido %.2f, velocidad de %.2f a %.2f mm/s.",
                comps.size(), r.chi2Reducido(), r.velocidades()[0], r.velocidades()[r.velocidades().length - 1]);
        if (campoVisible < 55) {
            detalle += String.format("<br>Las líneas exteriores de los sextetes con B &gt; %.0f T quedan fuera del "
                    + "intervalo: esos materiales se identifican peor.", campoVisible);
        }
        lblDetalle.setText("<html>" + detalle + "</html>");
        botonAnadir.setEnabled(sinIdentificar > 0);

        if (panelResultado.getParent() == null) {
            panelCentro.removeAll();
            panelCentro.add(panelResultado, BorderLayout.CENTER);
            panelCentro.revalidate();
        }
        panelCentro.repaint();
    }

    // Número de sitios del material en la huella (para decir "sitio N" solo si tiene varios)
    private int sitios(String material) {
        int n = 0;
        for (Componente c : ultimo.componentes()) {
            if (material.equals(c.material())) n = Math.max(n, c.sitio());
        }
        return n;
    }

    // Los componentes sin identificar pasan a ser un material nuevo de la biblioteca del usuario
    private void anadirABiblioteca() {
        if (ultimo == null) return;
        List<Componente> nuevos = new ArrayList<>();
        for (Componente c : ultimo.componentes()) {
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
