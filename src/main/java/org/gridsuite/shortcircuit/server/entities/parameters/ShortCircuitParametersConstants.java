/*
 * Copyright (c) 2025, RTE (http://www.rte-france.com)
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */
package org.gridsuite.shortcircuit.server.entities.parameters;

import com.powsybl.shortcircuit.VoltageRange;

import java.util.List;

/**
 * Shared constants for short circuit parameters.
 * @author Sylvain Bouzols <sylvain.bouzols at rte-france.com>
 */
public final class ShortCircuitParametersConstants {

    // This voltage intervals' definition is not clean and we could potentially lose some buses.
    // To be cleaned when VoltageRange uses intervals that are open on the right.
    // TODO: to be moved to RTE private config or to powsybl-rte-core
    public static final List<VoltageRange> CEI909_VOLTAGE_PROFILE = List.of(
            new VoltageRange(0, 199.999, 1.1),
            new VoltageRange(200.0, 299.999, 1.09),
            // To mainly manage 380kV & 400 kV nominal voltages in the network, and always major through
            // the CEI909 normative range coefficient to 420kV, we use the base 'voltage' 400kV
            // strictly equivalent to :
            // new VoltageRange(300.0, 410.0, 1.0, 420)
            new VoltageRange(300.0, 410.0, 1.05, 400)
    );

    private ShortCircuitParametersConstants() {
        // utility class
    }
}
